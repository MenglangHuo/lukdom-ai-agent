# Lesson 6: System Design — Security, Reliability, Observability & AI Evaluations

> **Goal**: Learn how `crm-agent` defends against all 10 production AI agent failure modes through zero-trust security, execution guardrails, HITL separation of duties, Redis coordination, distributed tracing, and automated evaluations.

---

## 1. Zero-Trust Multi-Tenant Security Architecture

In an AI system, **the LLM is treated as an untrusted user-space component—never as a security principal**.

```mermaid
flowchart TD
    Req["HTTP Request (Bearer JWT + optional X-Company-Id + X-Trace-Id)"] --> Trace["TraceCorrelationFilter (Bind traceId & MDC)"]
    Trace --> Sec["BronxJwtAuthFilter (RSA Signature, exp, iss, tokenUse)"]
    Sec --> Rev["TokenRevocationService (Redis -> users/system_admins token_version)"]
    Rev --> Ctx["TenantContextHolder + CallerTokenHolder"]
    Ctx --> AuthZ["Spring Security (anyRequest().authenticated())"]
    AuthZ --> PreTool["Pre-Tool Gate: ScopePolicyGuard + ToolAuthorizationService"]
    PreTool --> CrmCall["BronxCrmClient forwards Caller JWT + X-Company-Id to ../crm"]
    PreTool -.->|"Allow / Deny / Escalate"| Audit["AuditLogService (REQUIRES_NEW -> ai_audit_logs)"]
```

### Key Security Components & Where to Modify Them

| Layer | Implementation Class | How It Works |
|---|---|---|
| **HTTP Perimeter & CORS** | [SecurityConfig.java](../../src/main/java/com/bronx/ai/security/SecurityConfig.java), [CorsProperties.java](../../src/main/java/com/bronx/ai/security/CorsProperties.java) | Stateless sessions, CSRF disabled for bearer API, permits only `/actuator/health/**`, `/actuator/info`, and `DispatcherType.ASYNC` (for SSE completion). Returns RFC 7807 `401`/`403` via [ProblemSecurityHandler.java](../../src/main/java/com/bronx/ai/security/ProblemSecurityHandler.java). |
| **JWT & Identity Resolution** | [BronxJwtAuthFilter.java](../../src/main/java/com/bronx/ai/security/BronxJwtAuthFilter.java), [TenantContext.java](../../src/main/java/com/bronx/ai/security/TenantContext.java) | Verifies RS256/RS384/RS512 signatures using `JWT_PUBLIC_KEY`. Tenant users are locked to their JWT `companyId`; verified `SYSTEM_ADMIN` (`companyId == null`) resolves target tenant from `X-Company-Id` (failing closed if missing). |
| **Token Revocation** | [TokenRevocationService.java](../../src/main/java/com/bronx/ai/security/TokenRevocationService.java) | Checks `token_version` against Redis (`ai:{companyId}:auth:token-version:{userId}` or `ai:platform:auth:token-version:{userId}`) with PostgreSQL fallback (`users` / `system_admins`), logging `TOKEN_REVOKED`. |
| **Tool RBAC & Cross-User Guard** | [ToolAuthorizationService.java](../../src/main/java/com/bronx/ai/security/ToolAuthorizationService.java) | Checks `ToolDescriptor.requiredPermissions()` (`SELF:READ`, `ADMIN:COMPANY`, `ORDER:CREATE`, etc.) and blocks non-admins from querying another user's `targetUserId` (`TOOL_CROSS_USER_DENIED`). Zero CRM HTTP calls on denial. |
| **Immutable Audit Trail** | [AuditLogService.java](../../src/main/java/com/bronx/ai/audit/AuditLogService.java), [AuditLogController.java](../../src/main/java/com/bronx/ai/audit/api/AuditLogController.java) | Uses `@Transactional(propagation = Propagation.REQUIRES_NEW)` so denials/failures still persist even if the outer transaction rolls back. Scrubs secrets/PII from `details` JSONB. Admin-only `GET /api/v1/audit-logs`. |

---

## 2. Guardrails Against Looping & Cost Runaways

Without hard limits, a confused LLM can call the same search tool 50 times or burn through your API budget in seconds.

See [ExecutionLoopGuard.java](../../src/main/java/com/bronx/ai/reliability/guard/ExecutionLoopGuard.java), [RunBudgetTracker.java](../../src/main/java/com/bronx/ai/reliability/guard/RunBudgetTracker.java), and [LoopGuardProperties.java](../../src/main/java/com/bronx/ai/reliability/guard/LoopGuardProperties.java):

| Guardrail | Default (`application.yml`) | Enforced Where | Stop Reason (`LoopStopReason`) |
|---|---|---|---|
| **Max LLM Iterations** | `6` (`AGENT_MAX_TOOL_ITERATIONS`) | `AgentCheckpointAdvisor.adviseCall(...)` | `MAX_ITERATIONS_EXCEEDED` |
| **Max Tool Calls / Run** | `12` (`GUARD_MAX_TOOL_CALLS_PER_RUN`) | `ToolExecutionService.execute(...)` | `MAX_TOOL_CALLS_EXCEEDED` |
| **Duplicate Tool Call Loop** | `2` (`GUARD_MAX_DUPLICATE_CALLS`) | Canonical lexicographically sorted JSON SHA-256 signature in `ExecutionLoopGuard` | `DUPLICATE_TOOL_LOOP` |
| **Token Budget / Run** | `64,000` (`GUARD_MAX_TOKEN_BUDGET_PER_RUN`) | `AgentCheckpointAdvisor` (before turn + after `recordLlmTokens`) | `TOKEN_BUDGET_EXCEEDED` |
| **Wall-Clock Deadline** | `60s` (`GUARD_MAX_RUN_DURATION_SECONDS`) | Before every LLM turn & tool call | `RUN_TIMEOUT_EXCEEDED` |

When any limit trips, `ExecutionLoopGuard` throws `LoopGuardException`, which `AgentToolExecutionConfiguration` rethrows straight out of Spring AI's `ChatClient` loop. `AgentOrchestrator` records `LOOP_GUARD_TRIGGERED` in `ai_audit_logs` and terminates the run cleanly as `FAILED` with an explainable message.

---

## 3. Human-in-the-Loop (HITL) Approval & Separation of Duties

High-risk CRM mutations should **never** execute silently on an LLM's whim, and an AI agent (or the user who asked the AI) must **never** approve its own financial action.

### Risk Triggers (`RiskEscalationService`)
See [RiskEscalationService.java](../../src/main/java/com/bronx/ai/approval/service/RiskEscalationService.java) and [ApprovalProperties.java](../../src/main/java/com/bronx/ai/approval/config/ApprovalProperties.java):
- Any `FINANCIAL_MUTATION` tool (`createInvoiceFromOrder`, `voidInvoice`, `createPayment`) when `requireApprovalForFinancialMutations = true`.
- Bulk orders where summed `items[].quantity >= 10` (`highRiskOrderQuantityThreshold`).
- Payloads containing high-impact keywords (`void`, `refund`, `write-off`, `bulk`, `override`, `discount 100`).
- Confidence score `< 0.70` (`minConfidenceScore`).

### Pause & Resume Flow
1. **Pause**: [ApprovalExecutionBridge.java](../../src/main/java/com/bronx/ai/approval/service/ApprovalExecutionBridge.java) persists `AiApproval` (`status = PENDING`, `expires_at = now + 60m`, serialized `ApprovalProposal` with exact `toolName`, `args`, `idempotencyKey`) and throws `ApprovalRequiredException`.
2. **Client Response**: `AgentController` returns `202 Accepted` (or SSE `approval.required`) with `pendingApprovalId`. Zero CRM write calls occurred.
3. **Database-Enforced Separation of Duties**: Flyway `V4__approval_separation_of_duties.sql` enforces `CHECK (decided_by IS NULL OR decided_by <> requested_by)` directly in PostgreSQL, backed by [ApprovalService.java](../../src/main/java/com/bronx/ai/approval/service/ApprovalService.java) which rejects self-approval with `403 Forbidden` + `APPROVAL_SELF_DECISION_DENIED` audit log.
4. **Atomic Resumption**: A distinct user with `APPROVAL:DECIDE` (or Company Admin) calls `POST /api/v1/approvals/{id}/approve`. Under a Redis run lock, `ApprovalService` transitions the run `WAITING_APPROVAL -> EXECUTING` via CAS and calls `AgentOrchestrator.resumeApprovedRun(...)` **once**—executing the exact proposed tool and running `VerificationService` before completing.
5. **Expiration Sweep**: [ApprovalExpirationJob.java](../../src/main/java/com/bronx/ai/approval/service/ApprovalExpirationJob.java) runs `@Scheduled` every `60s` to expire overdue `PENDING` approvals and mark stuck runs `FAILED`.

---

## 4. Distributed Coordination & Crash Recovery

What happens if a user double-clicks "Send", two admins click "Approve" at the same millisecond, or the JVM restarts mid-run?

1. **Idempotency + Redis Lock Fencing**:
   - `AgentOrchestrator` acquires `ai:{companyId}:lock:idempotency:{key}` and `ai:{companyId}:lock:run:{runId}` via [DistributedLockService.java](../../src/main/java/com/bronx/ai/reliability/lock/DistributedLockService.java).
   - Identical `Idempotency-Key` + payload hash replays the existing run (`200 OK`, `replayed: true`); same key with a different payload throws `IdempotencyConflictException` (`409`).
   - Concurrent mutations on the same CRM resource (`order:123`, `invoice:45`) contend on `ai:{companyId}:lock:resource:...` via [ResourceLockKeyResolver.java](../../src/main/java/com/bronx/ai/reliability/lock/ResourceLockKeyResolver.java) -> `409 Conflict` + `COORDINATION_LOCK_CONFLICT` audit log.
2. **Crash Recovery (`AgentRecoveryService` + `StaleRunRecoveryJob`)**:
   - [StaleRunRecoveryJob.java](../../src/main/java/com/bronx/ai/agent/orchestrator/StaleRunRecoveryJob.java) sweeps `ai_agent_runs` stuck in recoverable states (`PLANNING`, `EXECUTING`, `VERIFYING`) older than `120s`.
   - [AgentRecoveryService.java](../../src/main/java/com/bronx/ai/agent/orchestrator/AgentRecoveryService.java) reloads prior successful `TOOL_CALL` steps into `AgentRunContext` so resumed runs replay already-succeeded CRM calls deterministically (using structural `JsonNode` equality) instead of creating duplicate orders!

---

## 5. Observability: End-to-End Trace Correlation & Token Cost Tracking

- **Trace Correlation**: [TraceCorrelationFilter.java](../../src/main/java/com/bronx/ai/observability/TraceCorrelationFilter.java) extracts sanitized `X-Trace-Id` or W3C `traceparent` (or generates a 32-char UUID), echoes `X-Trace-Id` on the HTTP response, and binds `CorrelationContextHolder` + SLF4J MDC (`traceId`, `companyId`, `userId`, `runId`, `conversationId`) configured in [logback-spring.xml](../../src/main/resources/logback-spring.xml).
  - Because Micrometer `Observation` scopes inside Spring Security / Spring AI temporarily swap MDC `traceId`, `CorrelationContextHolder`'s `ThreadLocal` remains authoritative so `ai_agent_runs.trace_id`, `ai_audit_logs.trace_id`, and `ai_usage_records.trace_id` always match!
- **Usage & Cost Telemetry**: [UsageTrackingService.java](../../src/main/java/com/bronx/ai/observability/UsageTrackingService.java) records prompt/completion/total tokens, latency, provider, model, and estimated USD cost into `ai_usage_records`, exposed via `GET /api/v1/usage` ([UsageController.java](../../src/main/java/com/bronx/ai/observability/api/UsageController.java)).
- **Health Probes**: [PgVectorHealthIndicator.java](../../src/main/java/com/bronx/ai/observability/PgVectorHealthIndicator.java) verifies PostgreSQL `vector` extension readiness under `/actuator/health`.

---

## 6. Automated AI Evaluation Harness (`com.bronx.ai.evaluation`)

To prove our defenses never regress as prompts or policies change, `crm-agent` includes a built-in evaluation framework:

- **Dataset**: [failure-modes-v1.json](../../src/main/resources/evaluations/failure-modes-v1.json) (`27` curated test cases spanning all `10` `EvaluationCategory` failure modes).
- **10 Evaluators (`FailureModeEvaluator` beans)** in `com.bronx.ai.evaluation.evaluator`:
  1. `ContextRagInjectionEvaluator` (Project 01)
  2. `ToolFailureResilienceEvaluator` (Project 02)
  3. `StateMachineReplayEvaluator` (Project 03)
  4. `MemoryPolicyIsolationEvaluator` (Project 04)
  5. `VerificationOutputEvaluator` (Project 05)
  6. `PermissionRbacEvaluator` (Project 06)
  7. `LoopBudgetGuardEvaluator` (Project 07)
  8. `ScopeDriftPlannerEvaluator` (Project 08)
  9. `ApprovalEscalationEvaluator` (Project 09)
  10. `CoordinationLockIsolationEvaluator` (Project 10)
- **Runner & API**: [EvaluationRunnerService.java](../../src/main/java/com/bronx/ai/evaluation/service/EvaluationRunnerService.java) + [EvaluationController.java](../../src/main/java/com/bronx/ai/evaluation/api/EvaluationController.java) (`POST /api/v1/evaluations/run`, `GET /api/v1/evaluations`, `GET /api/v1/evaluations/summary`) execute production validators/guards deterministically without polluting live circuit breakers or `ai_audit_logs`, persisting scores to `ai_evaluations`.

---

## 7. Quick-Reference Developer Cheat Sheet: "Where Do I Edit...?"

| Task You Need to Do | Primary File(s) to Open |
|---|---|
| Change LLM model, API key, or switch Ollama <-> Gemini/OpenAI | [application.yml](../../src/main/resources/application.yml#L48-L85), `.env`, [ModelRoutingService.java](../../src/main/java/com/bronx/ai/provider/ModelRoutingService.java) |
| Edit system instructions / AI formatting rules | [agent-system.st](../../src/main/resources/prompts/agent-system.st), [rag-system.st](../../src/main/resources/prompts/rag-system.st) |
| Add a new CRM read or write `@Tool` | `src/main/java/com/bronx/ai/tools/<domain>/*Tools.java` + [AllowedToolPolicy.java](../../src/main/java/com/bronx/ai/agent/planner/AllowedToolPolicy.java) + `WriteToolVerifier` |
| Adjust intent classification keywords or mixed-intent rules | [IntentClassifier.java](../../src/main/java/com/bronx/ai/agent/planner/IntentClassifier.java) |
| Tune RAG chunk size, overlap, topK, or similarity cutoff | [application.yml](../../src/main/resources/application.yml#L153-L161), [ChunkingService.java](../../src/main/java/com/bronx/ai/rag/ingestion/ChunkingService.java) |
| Adjust loop caps, token budget, or run timeout | [application.yml](../../src/main/resources/application.yml#L175-L180), [ExecutionLoopGuard.java](../../src/main/java/com/bronx/ai/reliability/guard/ExecutionLoopGuard.java) |
| Change HITL approval thresholds (qty, confidence, keywords) | [application.yml](../../src/main/resources/application.yml#L191-L198), [RiskEscalationService.java](../../src/main/java/com/bronx/ai/approval/service/RiskEscalationService.java) |
| Update CORS or JWT verification settings | [SecurityConfig.java](../../src/main/java/com/bronx/ai/security/SecurityConfig.java), [BronxJwtAuthFilter.java](../../src/main/java/com/bronx/ai/security/BronxJwtAuthFilter.java) |
| Update dashboard AI UI, quick prompts, or SSE proxy | [ai-copilot-drawer.tsx](../../../crm-dashboard/components/ai/ai-copilot-drawer.tsx), [ai-agent.ts](../../../crm-dashboard/lib/api/ai-agent.ts), [next.config.mjs](../../../crm-dashboard/next.config.mjs) |
