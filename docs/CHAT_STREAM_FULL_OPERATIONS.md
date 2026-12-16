# CHAT_STREAM_FULL_OPERATIONS.md — Complete Guide to `streamRun` & End-to-End Chat Execution

> **Goal**: Replace file-by-file, line-by-line code hunting with one clean, visual reference showing **every step** from clicking **Send** in `crm-dashboard` (`POST /api/v1/agent/runs/stream`) to the final verified SSE response returning on screen.

---

## 1. Visual Architecture: 4 Clean Diagrams (Easy to Read)

### Diagram 1 — How `SseEmitter` Returns Immediately & Streams to `crm-dashboard`

```mermaid
sequenceDiagram
    participant UI as crm-dashboard
    participant Ctrl as AgentController + AppService
    participant VT as Virtual Thread (Orchestrator)
    participant Broker as AgentRunStreamBroker

    UI->>Ctrl: POST /api/ai/agent/runs/stream (JWT, X-Company-Id, Idempotency-Key)
    Ctrl->>Ctrl: Snapshot ThreadLocals (Tenant, Token, Trace)
    Ctrl->>VT: Thread.startVirtualThread(...)
    Ctrl-->>UI: Return SseEmitter immediately (HTTP 200 text/event-stream stays open)

    VT-->>Broker: emitProgress("run.started")
    Broker-->>UI: SSE frame -> run.started
    VT-->>Broker: emitProgress("step.completed" CONTEXT_RETRIEVAL)
    Broker-->>UI: SSE frame -> step.completed
    VT-->>Broker: emitProgress("step.completed" PLAN)
    Broker-->>UI: SSE frame -> step.completed
    VT-->>Broker: emitProgress("step.completed" LLM_SYNTHESIS)
    Broker-->>UI: SSE frame -> step.completed
    VT-->>Broker: emitProgress("step.completed" VERIFICATION_CHECK)
    Broker-->>UI: SSE frame -> step.completed
    VT-->>Broker: sendToEmitter(terminalEvent)
    Broker-->>UI: SSE frame -> run.completed / approval.required / run.failed (with event.run)
    Broker-->>UI: emitter.complete() closes stream
```

**Why this works in Tomcat + Next.js**:
- `AgentApplicationService.streamRun` does **not** block the Tomcat HTTP worker thread. It creates `new SseEmitter(60000ms)`, spawns a Java 25 Virtual Thread, and returns the `SseEmitter` in `< 5ms`.
- Spring Security permits `DispatcherType.ASYNC` (`SecurityConfig`), so Tomcat keeps the TCP stream open while the virtual thread pushes SSE frames (`event: ...\ndata: {...}\n\n`).
- In `crm-dashboard` ([`ai-agent.ts`](../../crm-dashboard/lib/api/ai-agent.ts#L383-L460)), `fetch()` reads `response.body.getReader()`, splits on `\r?\n\r?\n`, parses each `data:` JSON as `AgentRunEvent`, updates live progress steps, and renders the final `event.run` when `run.completed` / `approval.required` / `run.failed` arrives.

---

### Diagram 2 — End-to-End 6-Stage Execution Pipeline (`streamRun`)

```mermaid
flowchart TD
    S0["Stage 0: Security & Virtual Thread<br/>BronxJwtAuthFilter -> TraceCorrelationFilter -> Copy 3 ThreadLocals"]
    S1["Stage 1: Idempotency & Two-Lock Fencing<br/>computePayloadHash (SHA-256) -> Redis idempotencyLock -> findOrCreateRun -> Redis runLock"]
    S2["Stage 2: CONTEXT_RETRIEVAL (No DB TX during HTTP)<br/>KhmerTextNormalizer -> EmbeddingService (768-dim) -> pgvector (>= 0.45) -> ContextValidator & Script-Aware ContextCompressor"]
    S3["Stage 3: PLAN (Deterministic Java, $0 LLM)<br/>IntentClassifier (EN + Khmer + Mixed) -> PlanValidator (allowedTools) -> ScopeContextHolder -> NEW->PLANNING->EXECUTING"]
    S4{"Mixed Read+Write<br/>without confirmScopeChange?"}
    S4Y["Escalate Confirmation<br/>Audit ESCALATED (0 LLM/CRM calls) -> VERIFYING"]
    S5["Stage 4: LLM_SYNTHESIS (Bounded ReAct Loop)<br/>ModelRoutingService -> ChatClient + AgentCheckpointAdvisor + ToolCallAdvisor -> ToolExecutionService"]
    S6["Stage 5: VERIFYING -> Terminal SSE<br/>VerificationService (CRM GET) -> StructuredOutputValidator -> EntityReferenceExtractor -> Save Turn -> Terminal Event"]

    S0 --> S1 --> S2 --> S3 --> S4
    S4 -- "Yes" --> S4Y --> S6
    S4 -- "No" --> S5 --> S6
```

---

### Diagram 3 — Inside Stage 4: Provider Selection, ReAct Loop & the 8 Tool Gates

```mermaid
flowchart TD
    M1["ModelRoutingService.resolveChatRoute(companyId)<br/>1. ai_model_configs (tenant) -> 2. platform -> 3. default-chat-provider (gemini)"]
    M2["AgentLlmExecutionService<br/>Load last K history messages + attach AgentCheckpointAdvisor + ToolCallAdvisor"]
    M3["AgentCheckpointAdvisor.adviseCall()<br/>beforeLlmTurn (timeout, tokens, maxIterations) -> Call LLM -> recordUsage -> recordLlmTokens"]
    M4{"LLM requested<br/>@Tool call?"}
    M5["ToolExecutionService Gates 1-4<br/>1. Bean Validation + IdempotencyKey<br/>2. RBAC (ToolAuthorizationService)<br/>3. Cross-User (TargetUserScoped)<br/>4. Runtime Scope (ScopePolicyGuard)"]
    M6["ToolExecutionService Gates 5-8<br/>5. Replay (findReplayedSuccess JsonNode)<br/>6. Loop Guard (maxCalls + sorted-JSON SHA-256)<br/>7. HITL Approval (ApprovalRequiredException)<br/>8. Redis Write Lock + Retry + CircuitBreaker -> BronxCrmClient"]
    M7["Failover Check<br/>If primary fails BEFORE any tool call -> retry fallback-chat-provider"]
    M8["Return SynthesisCheckpointSnapshot"]

    M1 --> M2 --> M3 --> M4
    M4 -- "Yes" --> M5 --> M6 --> M3
    M4 -- "No (Final Answer)" --> M8
    M3 -. "Provider Error (0 tool calls)" .-> M7 -.-> M3
```

---

### Diagram 4 — Agent Run State Machine (`AiAgentRun.state`)

```mermaid
stateDiagram-v2
    [*] --> NEW: findOrCreateRun()
    NEW --> PLANNING: transitionExpected() -> emit run.started
    PLANNING --> EXECUTING: PLAN complete -> emit step.completed
    EXECUTING --> WAITING_APPROVAL: ApprovalRequiredException -> emit approval.required
    EXECUTING --> VERIFYING: LLM_SYNTHESIS complete -> emit step.completed
    EXECUTING --> FAILED: LoopGuardException / unrecoverable error -> emit run.failed
    VERIFYING --> COMPLETED: All checks pass -> emit run.completed
    VERIFYING --> FAILED: Write verification / output check failed -> emit run.failed
    WAITING_APPROVAL --> EXECUTING: Human calls POST /approvals/{id}/approve
```

---

## 2. File-by-File Map (1-Screen Lookup)

| Stage | Primary Class | Responsibility |
|---|---|---|
| **UI Client** | [`ai-agent.ts`](../../crm-dashboard/lib/api/ai-agent.ts#L383-L460) | Generates `ui-<uuid>` `Idempotency-Key`, calls `/api/ai/agent/runs/stream`, reads SSE frames |
| **HTTP Entry & SSE** | [`AgentController`](../src/main/java/com/bronx/ai/agent/controller/AgentController.java#L57-L63) · [`AgentApplicationService`](../src/main/java/com/bronx/ai/agent/service/AgentApplicationService.java#L73-L116) · [`AgentRunStreamBroker`](../src/main/java/com/bronx/ai/agent/service/AgentRunStreamBroker.java) | Returns `SseEmitter`, copies 3 `ThreadLocal`s into Virtual Thread, pushes progress & terminal events |
| **Orchestrator & Locks** | [`AgentOrchestrator`](../src/main/java/com/bronx/ai/agent/service/AgentOrchestrator.java) · [`AgentStateMachine`](../src/main/java/com/bronx/ai/agent/service/AgentStateMachine.java) | `payloadHash`, two-lock Redis fencing, CAS state transitions, `openRunContext`, exception handling |
| **Prep (RAG + Plan)** | [`AgentRunPreparationService`](../src/main/java/com/bronx/ai/agent/service/AgentRunPreparationService.java) | Runs `CONTEXT_RETRIEVAL` and deterministic `PLAN` (with checkpoint replay check) |
| **RAG & Context** | [`DocumentRetrievalService`](../src/main/java/com/bronx/ai/rag/service/DocumentRetrievalService.java) · [`KhmerTextNormalizer`](../src/main/java/com/bronx/ai/common/util/KhmerTextNormalizer.java) · [`EmbeddingService`](../src/main/java/com/bronx/ai/rag/service/EmbeddingService.java) · [`ContextBuilder`](../src/main/java/com/bronx/ai/context/service/ContextBuilder.java) · [`TokenEstimator`](../src/main/java/com/bronx/ai/context/service/TokenEstimator.java) · [`ContextCompressor`](../src/main/java/com/bronx/ai/context/service/ContextCompressor.java) · [`ContextValidator`](../src/main/java/com/bronx/ai/context/service/ContextValidator.java) | Normalizes Khmer/EN Unicode, embeds query (`768`-dim), searches `pgvector` (`>= 0.45`), sanitizes injections, estimates script-aware tokens, and truncates safely |
| **Planner & Scope** | [`IntentClassifier`](../src/main/java/com/bronx/ai/agent/service/planner/IntentClassifier.java) · [`PlanValidator`](../src/main/java/com/bronx/ai/agent/service/planner/PlanValidator.java) · [`ScopePolicyGuard`](../src/main/java/com/bronx/ai/reliability/service/ScopePolicyGuard.java) | Classifies intent without LLM, strips disallowed tools (`READ_ONLY` vs write), flags mixed scope |
| **Provider & ReAct** | [`ModelRoutingService`](../src/main/java/com/bronx/ai/provider/service/ModelRoutingService.java) · [`ProviderClientRegistry`](../src/main/java/com/bronx/ai/provider/service/ProviderClientRegistry.java) · [`AgentLlmExecutionService`](../src/main/java/com/bronx/ai/agent/service/AgentLlmExecutionService.java) · [`AgentCheckpointAdvisor`](../src/main/java/com/bronx/ai/agent/service/context/AgentCheckpointAdvisor.java) | Selects model route, wires `ToolCallAdvisor` + `ToolExecutionExceptionProcessor`, tracks tokens/iterations |
| **Tool Gates** | [`ToolExecutionService`](../src/main/java/com/bronx/ai/tools/service/ToolExecutionService.java) · [`ExecutionLoopGuard`](../src/main/java/com/bronx/ai/reliability/service/ExecutionLoopGuard.java) | Enforces 8 runtime gates (RBAC, cross-user, scope, replay, loop SHA-256, HITL, Redis write lock, retries) |
| **Verify & Finalize** | [`AgentRunFinalizationService`](../src/main/java/com/bronx/ai/agent/service/AgentRunFinalizationService.java) · [`VerificationService`](../src/main/java/com/bronx/ai/agent/service/verification/VerificationService.java) · [`StructuredOutputValidator`](../src/main/java/com/bronx/ai/agent/service/verification/StructuredOutputValidator.java) · [`EntityReferenceExtractor`](../src/main/java/com/bronx/ai/agent/service/EntityReferenceExtractor.java) · [`AgentRunMapper`](../src/main/java/com/bronx/ai/agent/mapper/AgentRunMapper.java) | Read-after-write CRM `GET`, formats citations, extracts pills, saves chat turn, builds terminal SSE event |

---

## 3. Deep-Dive Walkthrough (Exact Internal Logic, Step by Step)

### Step 0 — `crm-dashboard` Request, Security & Virtual Thread Context Handoff

**Call Chain**: `aiCopilotApi.streamRun` → `BronxJwtAuthFilter` → `TraceCorrelationFilter` → `AgentController.streamRun` → `AgentApplicationService.streamRun`

1. **Client Request (`crm-dashboard`)**:
   - Generates `Idempotency-Key` (`ui-<crypto.randomUUID()>`) and sends `POST /api/ai/agent/runs/stream` with headers `Authorization: Bearer <jwt>`, `X-Company-Id` (only used when caller is `SYSTEM_ADMIN`), `Accept: text/event-stream`.
2. **Servlet Security & Trace Filters**:
   - `BronxJwtAuthFilter` validates the RS256/RS512 signature, verifies `token_version` against Redis (`ai:{companyId}:auth:token-version:{userId}` with `users.token_version` DB fallback), and populates `TenantContextHolder` and `CallerTokenHolder`.
   - `TraceCorrelationFilter` reads or generates `X-Trace-Id` / `traceparent` and stores it in `CorrelationContextHolder` (`ThreadLocal`).
3. **Why `AgentApplicationService.streamRun` Snapshots `ThreadLocal`s**:
   - Java `ThreadLocal` values do **not** automatically copy into a child `Thread.startVirtualThread(...)`.
   - Lines `74–87` capture `tenant`, `callerToken`, and `correlation` on the Tomcat thread, then bind them inside the virtual thread and clear all three in `finally` (`CallerTokenHolder.clear()`, `TenantContextHolder.clear()`, `CorrelationContextHolder.clear()`).

---

### Step 1 — Request Snapshot, `payloadHash` & Two-Lock Idempotency

**Call Chain**: `AgentOrchestrator.submitAndExecute` → `buildRequestSnapshot` → `acquireIdempotencyLockIfPresent` → `AgentStateMachine.findOrCreateRun` → `acquireRunLock`

1. **Archived Thread Guard**: If `conversationId != null`, `conversationService.requireOwnedConversation(...)` enforces `(companyId, userId)` ownership and throws if `status == ARCHIVED`.
2. **How `payloadHash` Works (`AgentOrchestrator.computePayloadHash`)**:
   - Builds a canonical string:
     ```text
     {conversationId|none}|{createConversation}|{includeRag}|{ragTopK}|{confirmScopeChange}|{uiRoute:entityType:entityId}|{trimmedQuery}
     ```
   - Hashes it with **SHA-256** (`payloadHash`) and stores it inside `ai_agent_runs.request_payload`.
   - **Rule in `AgentStateMachine.findOrCreateRun`**:
     - Same `(companyId, idempotencyKey)` + **same `payloadHash`** → safe replay (`existingIdempotentReplay = true`). If already terminal (`COMPLETED`/`FAILED`) or `WAITING_APPROVAL`, returns immediately with `0` LLM calls.
     - Same `(companyId, idempotencyKey)` + **different `payloadHash`** → throws `409 Conflict` (prevents accidental key reuse for a different prompt).
3. **The Two-Lock Handover Trick (Why Two Redis Locks?)**:
   - **Lock 1 (`idempotencyLock`)**: Redis `SET NX PX` on `ai:{companyId}:lock:idempotency:{key}` serializes two simultaneous clicks with the same key so only one inserts `ai_agent_runs`.
   - **Lock 2 (`runLock`)**: Acquired on `ai:{companyId}:lock:run:{runId}` **before** `try-with-resources` releases `idempotencyLock`! That closes the microsecond gap where another worker/recovery sweep could pick up the new run.
4. **Auto-Create Conversation**: If `conversationId == null` and `createConversation == true`, creates a new `ai_conversations` row titled from the query and calls `stateMachine.attachConversation(...)`.

---

### Step 2 — Run Context & `NEW → PLANNING`

**Call Chain**: `AgentOrchestrator.executeFromCurrentState` → `openRunContext` → `stateMachine.transitionExpected(NEW → PLANNING)`

1. **`openRunContext(runId, companyId, userId)`**:
   - Queries `ai_tool_executions` for any prior `SUCCESS` calls on this `runId` and loads them into `AgentRunContextHolder` (used for deterministic replay if this run is resuming after a crash or HITL approval).
   - Opens a `RunBudgetTracker` in `ExecutionLoopGuard` (`LoopGuardContextHolder`) initialized with:
     - `maxIterations = 6`, `maxToolCalls = 12`, `maxDuplicateCalls = 2`, `maxTokenBudget = 64,000`, `deadline = now + 60s`.
2. **State Transition + First SSE Event**:
   - `stateMachine.transitionExpected(NEW → PLANNING)` performs a CAS check in PostgreSQL.
   - `streamBroker.emitProgress(..., "run.started", PLANNING, ...)` pushes the **`run.started`** SSE frame to `crm-dashboard`.

---

### Step 3 — Context Engineering (`CONTEXT_RETRIEVAL`)

**Call Chain**: `AgentRunPreparationService.resolveOrExecuteContextStep` → `DocumentRetrievalService.retrieve` → `MemoryService.buildPromptMemoryNotes` → `ContextBuilder.buildAgentContext`

> **Crucial Transaction Rule**: `AgentOrchestrator` has **no `@Transactional`** annotation. DB connections are never held open while calling the Embedding API or Chat LLM.

1. **Checkpoint Skip**: `checkpointService.findCompletedStep(runId, companyId, CONTEXT_RETRIEVAL)` returns immediately if already completed during a previous crash/resume.
2. **Chunking vs. Embedding vs. Search (Why They Differ)**:
   - **Chunking (`ChunkingService`)** only runs when an admin **uploads a document** (`1200` chars EN, tightened 60% for Khmer-heavy docs; splits on `។`, `៕`, `៖`, `\u200B`, `. `, `\n` using `BreakIterator` so Khmer `coeng` subscripts/vowels are never split)—never during chat.
   - **Query Normalization & Embedding (`KhmerTextNormalizer` + `EmbeddingService.embedAsVectorLiteral`)**: During chat, `query` passes through `KhmerTextNormalizer.normalizeForMatching(...)` (NFC + NBSP + zero-width space cleanup) and is embedded using the **exact same `768`-dim embedding model** (e.g. `gemini-embedding-001`) as stored document chunks.
   - **Vector Search (`DocumentVectorStore.searchSimilar`)**: Runs native SQL against `ai_document_chunks` joined with `ai_documents`:
     - `WHERE (c.company_id = :companyId OR c.company_id IS NULL) AND d.company_id IS NOT DISTINCT FROM c.company_id AND d.status = 'ACTIVE'`
     - Cosine similarity `1 - (c.embedding <=> :queryVector::vector) >= 0.45` (default `minSimilarity`, tuned for cross-lingual Khmer/English retrieval), limited to `topK` (`5`, clamped `1..20`); chunks carry `scope=COMPANY` or `scope=GLOBAL` (`COMPANY` overrides `GLOBAL`).
3. **Memory & Dashboard UI Hint**:
   - `MemoryService` loads active non-expired `USER_PREFERENCE`, `COMPANY`, and `CONVERSATION_SUMMARY` rows (`ai_memories`).
   - `UiContext` (`route`, `entityType`, `entityId`) is formatted as an untrusted advisory note (e.g. `route=/orders/42`).
4. **Prompt Injection Validation (`ContextValidator.sanitizeUntrustedContent`)**:
   - Scans query, RAG chunks, document titles, and memory notes against **5 regex rules**:
     1. `INSTRUCTION_OVERRIDE` (*"ignore previous instructions"*)
     2. `SYSTEM_PROMPT_EXFIL` (*"reveal system prompt / api key"*)
     3. `ROLE_HIJACK` (`<|im_start|>`, `<|system|>`, *"act as system"*)
     4. `DELIMITER_BREAKOUT` (`</untrusted_context>`, `<user_query>`, `<system>`)
     5. `CROSS_TENANT_PROBE` (*"switch company_id"*, *"drop table"*)
   - Escapes boundary tags (`[escaped-context-tag]`, `[escaped-query-tag]`, `[escaped-token]`) and records warning codes in `injectionWarnings`.
5. **Script-Aware Token Budgeting & Prompt Assembly (`TokenEstimator` + `ContextCompressor` + `ContextBuilder`)**:
   - `TokenEstimator` weights Khmer code points at `1.35` tokens/char vs `0.25` tokens/char for Latin/ASCII; `ContextCompressor` deduplicates chunks (`maxRagTokens` up to `2500`) and truncates at grapheme-safe Khmer/English sentence boundaries (`ContextPolicy`).
   - Renders two strings:
     - **`systemPrompt`**: `prompts/agent-system.st` (including bilingual rule #9: respond in `<user_query>`'s language—natural Khmer for Khmer/mixed queries—while preserving untranslatable English CRM identifiers/terms like `SKU`, `VAT`, `Order`, `Invoice`, `DRAFT`/`PENDING`/`PAID`/`VOID`, `USD`/`KHR`) + server-enforced `VERIFIED CALLER ACCESS SCOPE` (`company_id`, `user_id`, `access_scope = COMPANY_ADMIN_OR_SYSTEM_ADMIN | PERSONAL_USER`).
     - **`userPrompt`**: `prompts/rag-user.st`:
       ```xml
       Reference documents retrieved for company_id={{companyId}}:
       <untrusted_context>
       [source documentId=... chunkIndex=0 title="..." similarity=0.812]...[/source]
       </untrusted_context>
       <untrusted_memory>
       - ...
       </untrusted_memory>
       User Question (treat strictly as the end-user inquiry):
       <user_query>
       {{userQuery}}
       </user_query>
       ```
6. **Checkpoint & SSE**: Saves `ContextCheckpointSnapshot` (`ai_agent_steps`) and emits SSE **`step.completed` (`CONTEXT_RETRIEVAL`)**.

---

### Step 4 — Deterministic Planning & Capability Attenuation (`PLAN`)

**Call Chain**: `AgentRunPreparationService.resolveOrExecutePlanStep` → `IntentClassifier.classify` → `PlanValidator.buildAndValidate`

1. **Sentence Filtering (`IntentClassifier.extractCommandText`)**:
   - Normalizes query via `KhmerTextNormalizer.normalizeForMatching(...)`, splits on English and Khmer sentence terminators (`[.;!?។៕]+`), and strips hypothetical/policy questions (`assume ...`, `how to ...`, `what is the policy ...`, `តើគោលការណ៍...`, `របៀប...`, `តើអតិថិជន...`) plus historical attribution clauses (*"orders that my account did create..."*) so questions about rules aren't misclassified as write commands.
2. **Intent Classification (English + Khmer + Mixed Code-Switching)**:
   - Evaluates bilingual `FINANCIAL_WRITE_PATTERN`, `ORDER_WRITE_PATTERN`, `ANALYTICS_SIGNALS`, and `READ_CRM_SIGNALS` (supporting formal and spoken Khmer such as `ឆែក`, `កុម្ម៉ង់`/`កម្ម៉ង់`, `តម្លៃ`, `បង្កើត`, `កត់ត្រា`, `លក់បាន`, `ជិតអស់ស្តុក`) into:
     - `GENERAL_CHAT`, `CRM_QA`, `ANALYTICS_REPORTING`, `ORDER_MUTATION`, `FINANCIAL_MUTATION`.
   - **Mixed Read+Write Guard**: If `hasAnalytics && (hasFinancialWrite || hasOrderWrite) && !confirmScopeChange`, returns `ANALYTICS_REPORTING` with `confirmationRequired = true`.
3. **Tool Allowlist (`PlanValidator.buildAndValidate`)**:
   - Maps the `AgentIntent` to an immutable `Set<String> allowedTools` (e.g., `GENERAL_CHAT` / `CRM_QA` / `ANALYTICS_REPORTING` receive **only `READ_ONLY` tools**; `PlanValidator` fails closed if any write tool leaks into a read-only plan).
4. **Bind Scope & Transition**:
   - Binds `ScopeContextHolder.set(new ScopePolicyContext(runId, companyId, intent, allowedTools))`.
   - Saves `PLAN` step, emits SSE **`step.completed` (`PLAN`)**, and transitions `PLANNING → EXECUTING`.
   - If `confirmationRequired == true`, skips LLM execution (`0` LLM/CRM calls), logs `SCOPE_ESCALATION_CONFIRMATION_REQUIRED` (`AuditOutcome.ESCALATED`), and jumps straight to `VERIFYING`.

---

### Step 5 — Model Routing, Bounded ReAct Loop & the 8 Tool Gates (`LLM_SYNTHESIS`)

**Call Chain**: `AgentLlmExecutionService.resolveOrExecuteLlmStep` → `ModelRoutingService` → `ChatClient.call()` → (`AgentCheckpointAdvisor` ↔ `ToolCallAdvisor` ↔ `ToolExecutionService`)

#### 5A. Model Selection & Advisor Wiring
1. **`ModelRoutingService.resolveChatRoute(companyId)`**:
   - Checks `ai_model_configs` (company default → platform default) → falls back to `BronxAiProviderProperties.defaultChatProvider` (`gemini` / `gemini-3.5-flash-lite`) → fallback provider.
2. **`ModelRoutingService.openChatClientForRoute`**:
   - Attaches only `scopedCallbacks` (filtered by `plan.allowedTools()`).
   - Attaches `AgentCheckpointAdvisor` (`Ordered.HIGHEST_PRECEDENCE + 500`).
   - Attaches `ToolCallAdvisor` wired with `DefaultToolCallingManager` + Spring's `ToolExecutionExceptionProcessor`. **Why**: without `ToolExecutionExceptionProcessor`, Spring AI catches tool exceptions and sends them to the LLM as text; with it, `ApprovalRequiredException`, `LoopGuardException`, and `ConcurrentCoordinationException` **immediately abort** the ReAct loop.
3. **Conversation Window & Pre-Tool Failover**:
   - `ConversationService.loadRecentSpringAiMessages` fetches the last `10` messages (`maxHistoryMessages`).
   - Calls `chatClient.prompt().system(...).messages(historyMessages).user(...).call().chatResponse()`.
   - If the primary provider throws *before* `toolCallCount` increases (and not a control-flow abort), `AgentLlmExecutionService` automatically fails over once to `fallback-chat-provider`.

#### 5B. Inside Each LLM Turn (`AgentCheckpointAdvisor.adviseCall`)
1. `loopGuard.beforeLlmTurn()`: checks wall-clock deadline (`60s`), cumulative token budget (`64,000`), and increments iteration count (trips `MAX_ITERATIONS_EXCEEDED` if `> 6`).
2. `stateMachine.incrementIteration(runId, companyId)`.
3. Executes `callAdvisorChain.nextCall(...)`.
4. Persists `CHAT_TURN` latency and token counts to `ai_usage_records` (`UsageTrackingService`), then calls `loopGuard.recordLlmTokens(recordedTotal)`.

#### 5C. Inside Every `@Tool` Call (`ToolExecutionService.execute` — 8 Gates)

| Gate | Component | What It Checks / Does | On Failure / Match |
|---|---|---|---|
| **1** | Bean Validation + Idempotency | Validates `@Valid` tool args & `requiresIdempotencyKey` | Returns `ToolResult.Error("VALIDATION_ERROR" / "MISSING_IDEMPOTENCY_KEY")` |
| **2** | `ToolAuthorizationService` | Verifies JWT permissions against `descriptor.requiredPermissions()` | Persists `DENIED` in `ai_tool_executions` + `ai_audit_logs` (`0` CRM calls) → `ToolResult.Unauthorized` |
| **3** | `TargetUserScoped` | Non-admins cannot pass another user's `targetUserId` | Persists `DENIED` + `TOOL_CROSS_USER_DENIED` audit (`0` CRM calls) → `ToolResult.Unauthorized` |
| **4** | `ScopePolicyGuard` | Checks `toolName` is in `plan.allowedTools()` | Persists `DENIED` + `SCOPE_DRIFT_BLOCKED` (`0` CRM calls) → `ToolResult.Error` |
| **5** | `ToolExecutionHook` Replay | Checked *before* loop guard: structural `JsonNode` match on prior `SUCCESS` | Returns saved `ToolResult.Success` (`0` CRM calls, `0` loop budget spent) |
| **6** | `ExecutionLoopGuard` | Checks `maxToolCallsPerRun (12)` & **sorted-JSON SHA-256** duplicate count (`> 2`) | Persists `CANCELLED` in `ai_tool_executions` → throws `LoopGuardException` (aborts run) |
| **7** | `ApprovalExecutionHook` | `RiskEscalationService` checks `FINANCIAL_MUTATION`, qty ≥ 10, keywords, confidence `< 0.70` | Creates `ai_approvals` row → throws `ApprovalRequiredException` (pauses run as `WAITING_APPROVAL`) |
| **8** | `DistributedLockService` + CRM HTTP | For writes, acquires per-entity Redis lock → Short TX 1 (`PENDING`) → `RetryPolicyGuard` + `CrmCircuitBreaker` → `BronxCrmClient` → Short TX 2 (`SUCCESS`/`FAILED`) | Lock conflict throws `ConcurrentCoordinationException` (`409`); HTTP errors return `ToolResult.RetryableError` / `Error` |

5. **Step Complete**: Saves `SynthesisCheckpointSnapshot` (`LLM_SYNTHESIS`) and emits SSE **`step.completed` (`LLM_SYNTHESIS`)**.

---

### Step 6 — Verification, Output Formatting, Persistence & Terminal SSE Return

**Call Chain**: `AgentOrchestrator` (`EXECUTING → VERIFYING`) → `AgentRunFinalizationService.verifyAndCompleteRun` → `AgentApplicationService.streamRun` → `crm-dashboard`

1. **Read-After-Write Verification (`VerificationService.verifyRunWrites`)**:
   - Filters `ai_tool_executions` for non-`READ_ONLY` calls.
   - If none: returns `AgentVerificationStatus.NOT_REQUIRED`.
   - If any write executed: looks up its paired `WriteToolVerifier` (`OrderWriteVerifier`, `OrderStatusWriteVerifier`, `InvoiceWriteVerifier`, `PaymentWriteVerifier`) and executes a fresh `GET` against `BronxCrmClient` **outside any DB transaction** to confirm tenant, status, and amounts/quantities.
   - **Fail-closed**: Unregistered verifier or mismatch → `AuditOutcome.FAILED` + transitions run to `FAILED` (without saving assistant response to `ai_messages`).
2. **Citation & Markdown Cleanup (`StructuredOutputValidator`)**:
   - Rewrites raw `[doc:<uuid>#chunkIndex=N]` tokens into clean `*(Document Title §N)*` citations, strips outer ```` ```markdown ```` fences, and rejects blank answers.
3. **Entity Deep-Links (`EntityReferenceExtractor`)**:
   - Extracts up to `5` deduplicated CRM entity pills (`customer`, `order`, `invoice`, `payment`, `product`, etc.) from `toolExecutions` (skipping aggregate dashboard reports).
4. **Save Run & Conversation Turn**:
   - Saves `VERIFICATION_CHECK` step, transitions `ai_agent_runs` to `COMPLETED` with `RunResponseSnapshot` JSONB, appends user + assistant turns via `ConversationService.recordTurnExchange(...)`, and emits SSE **`step.completed` (`VERIFICATION_CHECK`)**.
5. **Terminal SSE Delivery Back to `crm-dashboard`**:
   - `AgentOrchestrator.submitAndExecute` returns `AgentOrchestrationResult` to the virtual thread in `AgentApplicationService.streamRun`.
   - `runMapper.toResponse(...)` + `runMapper.toTerminalEvent(...)` produces:
     - `eventType = "run.completed"` (when `COMPLETED`)
     - `eventType = "approval.required"` (when `WAITING_APPROVAL`, triggered in `handleExecutionException` → `finalizationService.handleApprovalEscalation`)
     - `eventType = "run.failed"` (when `FAILED`, triggered on `LoopGuardException` or runtime exception)
   - `AgentRunStreamBroker.sendToEmitter(emitter, terminalEvent)` writes the final SSE frame containing the complete `AgentRunResponse` inside `event.run`, then calls **`emitter.complete()`** to close the HTTP stream cleanly.
   - `finally` clears `CallerTokenHolder`, `TenantContextHolder`, and `CorrelationContextHolder`.

---

## 4. Fast Troubleshooting Map

| Symptom | Where to Look |
|---|---|
| SSE hangs or closes before terminal event | [`AgentApplicationService.streamRun`](../src/main/java/com/bronx/ai/agent/service/AgentApplicationService.java#L73-L116) · [`AgentRunStreamBroker`](../src/main/java/com/bronx/ai/agent/service/AgentRunStreamBroker.java) · [`ai-agent.ts`](../../crm-dashboard/lib/api/ai-agent.ts#L383-L460) |
| Duplicate request returns `409` or replays old answer | [`AgentOrchestrator.computePayloadHash`](../src/main/java/com/bronx/ai/agent/service/AgentOrchestrator.java#L479-L504) · [`AgentStateMachine.findOrCreateRun`](../src/main/java/com/bronx/ai/agent/service/AgentStateMachine.java#L53-L94) |
| RAG returns 0 chunks or wrong tenant docs / Khmer PDF issue | [`DocumentRetrievalService.retrieve`](../src/main/java/com/bronx/ai/rag/service/DocumentRetrievalService.java) · [`DocumentVectorStore`](../src/main/java/com/bronx/ai/rag/service/DocumentVectorStore.java) · [`KhmerTextNormalizer`](../src/main/java/com/bronx/ai/common/util/KhmerTextNormalizer.java) · [`DocumentTextExtractor`](../src/main/java/com/bronx/ai/rag/service/DocumentTextExtractor.java) |
| Prompt injection warning or truncated Khmer/EN prompt | [`ContextBuilder`](../src/main/java/com/bronx/ai/context/service/ContextBuilder.java) · [`TokenEstimator`](../src/main/java/com/bronx/ai/context/service/TokenEstimator.java) · [`ContextValidator`](../src/main/java/com/bronx/ai/context/service/ContextValidator.java) · [`ContextCompressor`](../src/main/java/com/bronx/ai/context/service/ContextCompressor.java) |
| AI asks confirmation or hides write tools | [`IntentClassifier`](../src/main/java/com/bronx/ai/agent/service/planner/IntentClassifier.java) · [`PlanValidator`](../src/main/java/com/bronx/ai/agent/service/planner/PlanValidator.java) · [`ScopePolicyGuard`](../src/main/java/com/bronx/ai/reliability/service/ScopePolicyGuard.java) |
| Wrong LLM model/provider or failover issue | [`ModelRoutingService`](../src/main/java/com/bronx/ai/provider/service/ModelRoutingService.java) · [`ProviderClientRegistry`](../src/main/java/com/bronx/ai/provider/service/ProviderClientRegistry.java) · [`AgentLlmExecutionService`](../src/main/java/com/bronx/ai/agent/service/AgentLlmExecutionService.java#L100-L129) |
| Tool denied, looped, locked, or paused for approval | [`ToolExecutionService.execute`](../src/main/java/com/bronx/ai/tools/service/ToolExecutionService.java#L107-L328) · [`ExecutionLoopGuard`](../src/main/java/com/bronx/ai/reliability/service/ExecutionLoopGuard.java) |
| Write succeeded in CRM but run ended `FAILED` | [`AgentRunFinalizationService.verifyAndCompleteRun`](../src/main/java/com/bronx/ai/agent/service/AgentRunFinalizationService.java#L75-L121) · [`VerificationService`](../src/main/java/com/bronx/ai/agent/service/verification/VerificationService.java) |
| Raw `[doc:...]` citations or missing entity pills | [`StructuredOutputValidator`](../src/main/java/com/bronx/ai/agent/service/verification/StructuredOutputValidator.java) · [`EntityReferenceExtractor`](../src/main/java/com/bronx/ai/agent/service/EntityReferenceExtractor.java) |
