# Lesson 5: AI Agent Orchestration, ReAct Tool Calling, Memory & Verification

> **Goal**: Walk line-by-line through how the AI Agent plans intent, filters available tools, executes a durable ReAct loop against Bronx CRM REST APIs, manages multi-turn memory, and verifies every write before saying "Done".

---

## 1. The Durable Agent State Machine

Every prompt submitted to `POST /api/v1/agent/runs` or `/stream` creates a persistent row in `ai_agent_runs` managed by [AgentStateMachine.java](../../src/main/java/com/bronx/ai/agent/state/AgentStateMachine.java) and [AgentRunState.java](../../src/main/java/com/bronx/ai/agent/domain/AgentRunState.java):

```mermaid
stateDiagram-v2
    [*] --> NEW
    NEW --> PLANNING: Idempotency key registered
    PLANNING --> WAITING_APPROVAL: Unconfirmed scope escalation or pre-gate
    PLANNING --> EXECUTING: Intent & tool allowlist validated
    PLANNING --> FAILED: Scope / policy / validation failure
    WAITING_APPROVAL --> EXECUTING: Authorized human approves (not requester)
    WAITING_APPROVAL --> FAILED: Rejected, cancelled, or expired
    EXECUTING --> WAITING_APPROVAL: Tool triggers RiskEscalationService (ApprovalRequiredException)
    EXECUTING --> VERIFYING: ChatClient loop finished cleanly
    EXECUTING --> FAILED: LoopGuard / Timeout / Unrecoverable error
    VERIFYING --> COMPLETED: All write tools VERIFIED + Output valid
    VERIFYING --> FAILED: Read-after-write mismatch or missing verifier
    COMPLETED --> [*]
    FAILED --> [*]
```

Every major milestone inside a run is also persisted to `ai_agent_steps` (`PLAN`, `RAG_RETRIEVAL`, `LLM_CALL`, `TOOL_CALL`, `VERIFICATION`, `APPROVAL_REQUEST`) by [StepCheckpointService.java](../../src/main/java/com/bronx/ai/agent/state/StepCheckpointService.java).

---

## 2. Intent Classification & Scope Drift Defense (`agent.planner`)

Before calling any LLM, [AgentOrchestrator.java](../../src/main/java/com/bronx/ai/agent/orchestrator/AgentOrchestrator.java) runs deterministic planning to stop **Scope Drift** (e.g., a user asks *"Analyze today's revenue and issue an invoice for order #5"*):

1. **[IntentClassifier.java](../../src/main/java/com/bronx/ai/agent/planner/IntentClassifier.java)** classifies the prompt into one of 5 `AgentIntent` values:
   - `GENERAL_CHAT` (read-only)
   - `CRM_QA` (read-only)
   - `ANALYTICS_REPORTING` (read-only)
   - `ORDER_MUTATION` (allows writes in `order` domain)
   - `FINANCIAL_MUTATION` (allows writes in `invoice`, `payment`, `order` domains)
   - **Smart Non-Command Filtering**: Ignores hypothetical/policy sentences (`"how to create invoice..."`, `"what is the policy for..."`) and historical attribution clauses (`"orders that my account created..."`) so read-only policy questions don't falsely trigger write escalation!
   - **Mixed Read+Write Gate**: If a prompt combines analytics signals (`"summarize"`, `"revenue"`, `"compare"`) with a real write command and `confirmScopeChange == false`, the orchestrator **pauses cleanly** with `SCOPE_ESCALATION_CONFIRMATION_REQUIRED` before calling the LLM or CRM.
2. **[AllowedToolPolicy.java](../../src/main/java/com/bronx/ai/agent/planner/AllowedToolPolicy.java)**:
   - **Capability Attenuation**: For `GENERAL_CHAT`, `CRM_QA`, and `ANALYTICS_REPORTING`, it strips **all** write `@Tool` callbacks so the LLM literally cannot see or invoke `createDraftOrder`, `voidInvoice`, or `createPayment`!
3. **[PlanValidator.java](../../src/main/java/com/bronx/ai/agent/planner/PlanValidator.java)** & **[ScopePolicyGuard.java](../../src/main/java/com/bronx/ai/reliability/guard/ScopePolicyGuard.java)**:
   - Double-checks the plan before `EXECUTING` and verifies every tool call at runtime inside `ToolExecutionService` against `ScopeContextHolder`.

---

## 3. How Spring AI `@Tool`s Work (`com.bronx.ai.tools`)

`crm-agent` registers **27 `@Tool` methods** across **8 `CrmToolModule` components**, collected automatically by [ToolRegistry.java](../../src/main/java/com/bronx/ai/tools/ToolRegistry.java) via Spring AI's `MethodToolCallbackProvider`:

| Domain Module | File | `@Tool` Methods (Risk Level) |
|---|---|---|
| **Identity** | [UserIdentityTools.java](../../src/main/java/com/bronx/ai/tools/identity/UserIdentityTools.java) | `getMyProfile` (`READ_ONLY`), `searchCompanyUsers` (`READ_ONLY`, Admin only), `getUserById` (`READ_ONLY`, `TargetUserScoped`) |
| **Customer** | [CustomerTools.java](../../src/main/java/com/bronx/ai/tools/customer/CustomerTools.java) | `searchCustomers`, `getCustomerById` (`READ_ONLY`) |
| **Product** | [ProductTools.java](../../src/main/java/com/bronx/ai/tools/product/ProductTools.java) | `searchProducts`, `getProductById` (`READ_ONLY`) |
| **Inventory** | [InventoryTools.java](../../src/main/java/com/bronx/ai/tools/inventory/InventoryTools.java) | `searchStock`, `getAvailableStock`, `getLowStockProducts` (`READ_ONLY`) |
| **Order** | [OrderTools.java](../../src/main/java/com/bronx/ai/tools/order/OrderTools.java) | `searchOrders`, `getMyOrders` (`TargetUserScoped`), `getOrderById`, `getOrderByNumber` (`READ_ONLY`); `createDraftOrder`, `updateOrderStatus` (`HIGH_RISK_WRITE`) |
| **Invoice** | [InvoiceTools.java](../../src/main/java/com/bronx/ai/tools/invoice/InvoiceTools.java) | `searchInvoices`, `getInvoiceById`, `getInvoiceByNumber` (`READ_ONLY`); `createInvoiceFromOrder`, `voidInvoice` (`FINANCIAL_MUTATION`) |
| **Payment** | [PaymentTools.java](../../src/main/java/com/bronx/ai/tools/payment/PaymentTools.java) | `searchPayments`, `getPaymentById`, `getPaymentsByInvoice` (`READ_ONLY`); `createPayment` (`FINANCIAL_MUTATION`) |
| **Report** | [ReportTools.java](../../src/main/java/com/bronx/ai/tools/report/ReportTools.java) | `getDashboardSummary`, `getIncomeComparison` (`READ_ONLY`, `TargetUserScoped`) |

### The 10-Step Gate Inside `ToolExecutionService.execute(...)`

Every single `@Tool` delegates its actual execution to [ToolExecutionService.java](../../src/main/java/com/bronx/ai/tools/audit/ToolExecutionService.java#L139). Here is the exact order of checks before a single HTTP byte reaches `crm`:

1. **Bean Validation**: Validates `@Valid` / `@Positive` / `@Pattern` annotations on tool input records; returns `ToolResult.Error("VALIDATION_ERROR", ...)` on bad args so the LLM can self-correct.
2. **Idempotency-Key Guard**: Rejects write tools (`requiresIdempotencyKey() == true`) if `idempotencyKey` is blank.
3. **Runtime Scope Guard (`ScopePolicyGuard`)**: Ensures the tool is in the current run's `AllowedToolPolicy` allowlist (logs `SCOPE_DRIFT_BLOCKED` + returns `Unauthorized` if violated).
4. **Server-Side RBAC (`ToolAuthorizationService`)**: Checks `TenantContext` permissions **and** if the input implements [TargetUserScoped.java](../../src/main/java/com/bronx/ai/tools/TargetUserScoped.java), enforces `targetUserId == caller.userId()` unless `tenant.isCompanyAdmin()`!
5. **Replay Check (`AgentToolExecutionHook`)**: If resuming a crashed run, compares parsed `JsonNode` argument trees structurally against prior `SUCCESS` steps and replays cached output without duplicating CRM calls.
6. **Loop & Budget Guard (`ExecutionLoopGuard`)**: Checks wall-clock deadline, max tool calls (`12`), and canonical SHA-256 duplicate-call threshold (`2`). Throws `LoopGuardException` on trip (aborts ReAct loop).
7. **HITL Approval Gate (`ApprovalExecutionBridge`)**: Calls `RiskEscalationService.assess(...)`. If approval is required and not yet `APPROVED`, persists `ai_approvals` (`PENDING`) and throws `ApprovalRequiredException` (aborts ReAct loop cleanly -> HTTP `202` / SSE `approval.required`).
8. **Distributed Resource Write Lock (`DistributedLockService`)**: For mutations, acquires `ai:{companyId}:lock:resource:...` via `ResourceLockKeyResolver` to prevent concurrent writes to the same customer/order/invoice.
9. **Resilient HTTP Call (`RetryPolicyGuard` + `CrmCircuitBreaker` + `BronxCrmClient`)**: Forwards caller's Bearer JWT + `X-Company-Id` + `Idempotency-Key` to `crm` and unwraps `ApiResponse<T>`.
10. **Audit & Step Checkpoint**: Records `ai_tool_executions` (`SUCCESS`/`ERROR`/`DENIED`/`CANCELLED`) and `ai_agent_steps` in short `TransactionTemplate`s.

---

## 4. Conversation History & Long-Term Memory (`conversation` + `memory`)

Implemented in Project 04:
- **Short-Term Working Memory ([ConversationService.java](../../src/main/java/com/bronx/ai/conversation/service/ConversationService.java))**:
  - Conversations (`ai_conversations`) are strictly owned by `(company_id, user_id)`—even users in the same company cannot read each other's private chats.
  - Feeds a bounded sliding window (`maxHistoryMessages = 10` from `MemoryProperties`) of prior `USER` and `ASSISTANT` turns into Spring AI `ChatClient` as typed `UserMessage` / `AssistantMessage` objects.
  - When message count exceeds `summaryTriggerMessages` (`16`), older turns are rolled into a `CONVERSATION_SUMMARY` memory so context stays compact.
  - **Verification Rule**: Assistant replies are persisted to `ai_messages` **only after** verification succeeds (failed/unverified runs don't pollute future chat history!).
- **Long-Term Memory ([MemoryService.java](../../src/main/java/com/bronx/ai/memory/service/MemoryService.java) + [MemoryPolicyValidator.java](../../src/main/java/com/bronx/ai/memory/service/MemoryPolicyValidator.java))**:
  - Three scopes (`MemoryScope`): `USER_PREFERENCE` (user-private, 90-day default TTL), `COMPANY` (admin-only writes, shared across company), and `CONVERSATION_SUMMARY`.
  - **Anti-Staleness Blocker**: `MemoryPolicyValidator` rejects saving live CRM prices, stock quantities, invoice balances, or permission overrides into memory—forcing the agent to always read live CRM APIs for operational facts.
  - Upserts replace active keys cleanly via Flyway `V3` partial unique indexes (`uq_ai_memories_active_user_key`, `uq_ai_memories_active_company_key`).

---

## 5. Post-Write Verification & Entity Deep-Links (`agent.verification`)

An LLM saying *"I created order #105"* is never trusted on its own. Before `AgentStateMachine` can transition `VERIFYING -> COMPLETED`:

1. **[VerificationService.java](../../src/main/java/com/bronx/ai/agent/verification/VerificationService.java)** collects every non-`READ_ONLY` execution from the run:
   - If no writes occurred -> `AgentVerificationStatus.NOT_REQUIRED`.
   - If a write tool lacks a registered `WriteToolVerifier` bean -> **fails closed** (`FAILED`).
   - Otherwise calls the matching `WriteToolVerifier` **outside any open DB transaction**:
     - [OrderWriteVerifier.java](../../src/main/java/com/bronx/ai/agent/verification/OrderWriteVerifier.java) (`createDraftOrder`): `GET /v1/orders/{id}` confirming `companyId`, active non-void/non-deleted status, `customerId`, and summed `(variantId, quantity)` line items.
     - [OrderStatusWriteVerifier.java](../../src/main/java/com/bronx/ai/agent/verification/OrderStatusWriteVerifier.java) (`updateOrderStatus`): `GET /v1/orders/{id}` confirming target `status`.
     - [InvoiceWriteVerifier.java](../../src/main/java/com/bronx/ai/agent/verification/InvoiceWriteVerifier.java) (`createInvoiceFromOrder`, `voidInvoice`): `GET /v1/invoices/{id}`.
     - [PaymentWriteVerifier.java](../../src/main/java/com/bronx/ai/agent/verification/PaymentWriteVerifier.java) (`createPayment`): `GET /v1/payments/{id}`.
     - Shared checks live in [CrmVerificationSupport.java](../../src/main/java/com/bronx/ai/agent/verification/CrmVerificationSupport.java).
2. **[StructuredOutputValidator.java](../../src/main/java/com/bronx/ai/agent/verification/StructuredOutputValidator.java)** ensures the final answer is non-blank and normalizes citations/markdown.
3. **[EntityReferenceExtractor.java](../../src/main/java/com/bronx/ai/agent/orchestrator/EntityReferenceExtractor.java)** extracts up to `5` clickable dashboard deep-links (`entityReferences`, e.g., `/orders/105`, `/invoices/88`) from successful tool responses mentioned in the answer (skipping aggregate report tools).

---

## 6. Developer Recipe: How to Add a New CRM `@Tool`

Let's say you want to add `getCustomerBalance` (read-only) or `cancelOrder` (write):

1. **Create or edit the domain `*Tools` class** in `com.bronx.ai.tools.<domain>` implementing `CrmToolModule`.
2. **Define a `ToolDescriptor`**:
   - Set `ToolRiskLevel` (`READ_ONLY`, `LOW_RISK_WRITE`, `HIGH_RISK_WRITE`, or `FINANCIAL_MUTATION`).
   - Set exact CRM permission(s) matching `../crm` `@RequiresPermission`.
   - Set `requiresIdempotencyKey = true` for any write!
3. **Define a validated Java `record` input**:
   - Add Bean Validation (`@Positive`, `@NotBlank`, `@Pattern`).
   - Implement `TargetUserScoped` if the tool accepts an optional `targetUserId`!
4. **Delegate to `executionService.execute(...)`** calling `BronxCrmClient`:
   - `ToolRegistry` picks up your new `@Tool` automatically at startup.
5. **Update `AllowedToolPolicy` & `IntentClassifier`** (if adding a new write domain) so the planner includes it in the right `AgentIntent`.
6. **Mandatory for Write Tools**: Implement a `WriteToolVerifier` bean in `com.bronx.ai.agent.verification` (reusing `CrmVerificationSupport`). If you forget, `VerificationService` will fail closed!
7. **Add tests**: Unit test validation + verifier + RBAC denial, plus integration coverage.
