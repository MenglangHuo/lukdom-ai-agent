# Lesson 3: Design Patterns Implemented in Production (`crm-ai-agent`)

> **Goal**: Understand *why* the codebase is written the way it is—so when you read or modify a class, you recognize the exact pattern in play and keep the architecture clean.

---

## Overview of Patterns Used

| # | Design Pattern | Where Implemented | Problem It Solves |
|---|---|---|---|
| 1 | **SPI Hook / Dependency Inversion** | `ToolExecutionHook`, `ApprovalExecutionHook`, `WriteToolVerifier` | Breaks circular dependencies between `tools`, `approval`, and `agent` |
| 2 | **Finite State Machine + CAS + Optimistic Locking** | `AgentRunState`, `AgentStateMachine` | Prevents illegal state jumps and concurrent double-completion |
| 3 | **Spring AI Interceptor / Advisor Chain** | `AgentCheckpointAdvisor`, `ToolCallAdvisor`, `AgentToolExecutionConfiguration` | Enforces token budgets, iteration tracking, and instant loop-abort on escalation |
| 4 | **Sealed Algebraic Result Envelope** | `ToolResult<T>`, `ApprovalGateOutcome` | Eliminates raw exception leaks to LLMs and forces exhaustive handling |
| 5 | **Strategy + Registry Dispatch** | `ModelRoutingService`, `FailureModeEvaluator`, `ToolRegistry` | Decouples callers from LLM vendors, evaluators, and tool implementations |
| 6 | **Scoped ThreadLocal Context + Virtual Thread Propagation** | `TenantContextHolder`, `CallerTokenHolder`, `CorrelationContextHolder`, `AgentApplicationService` | Flows tenant identity, JWT, and trace IDs safely without polluting method signatures |
| 7 | **Per-Domain Circuit Breaker + Guarded Retry** | `CrmCircuitBreaker`, `RetryPolicyGuard` | Stops retry storms against `crm` and prevents duplicate non-idempotent writes |
| 8 | **Distributed Redis Lock + Lua Fencing + AutoCloseable Lease** | `DistributedLockService`, `TenantLockKey`, `ResourceLockKeyResolver` | Serializes concurrent runs, approvals, and CRM writes safely across pods |
| 9 | **Split Short-Transaction (`TransactionTemplate`)** | `DocumentIngestionService`, `ToolExecutionService`, `VerificationService` | Keeps PostgreSQL Hikari connections free during slow LLM / HTTP calls |

---

## Pattern 1: SPI Hook Pattern (Breaking Circular Dependencies)

### The Problem
`ToolExecutionService` (in `com.bronx.ai.tools.audit`) needs to:
1. Checkpoint tool start/finish in `ai_agent_steps` (owned by `com.bronx.ai.agent.state`).
2. Check HITL approval rules before running a mutation (owned by `com.bronx.ai.approval.service`).

If `tools` imported `agent` or `approval` directly, and `agent` / `approval` already import `tools`, Spring fails with a **BeanCurrentlyInCreationException (circular dependency)** and your modular boundaries collapse.

### How It's Implemented
1. **`tools` defines small SPI interfaces**:
   - [ToolExecutionHook.java](../../src/main/java/com/bronx/ai/tools/audit/ToolExecutionHook.java)
   - [ApprovalExecutionHook.java](../../src/main/java/com/bronx/ai/tools/audit/ApprovalExecutionHook.java)
2. **Downstream modules implement them**:
   - [AgentToolExecutionHook.java](../../src/main/java/com/bronx/ai/agent/state/AgentToolExecutionHook.java) implements `ToolExecutionHook`.
   - [ApprovalExecutionBridge.java](../../src/main/java/com/bronx/ai/approval/service/ApprovalExecutionBridge.java) implements `ApprovalExecutionHook`.
3. **Lazy resolution via `ObjectProvider<T>`**:
   - Inside [ToolExecutionService.java](../../src/main/java/com/bronx/ai/tools/audit/ToolExecutionService.java#L112-L136) and [ApprovalExecutionBridge.java](../../src/main/java/com/bronx/ai/approval/service/ApprovalExecutionBridge.java#L44-L53), cross-module hooks/registries are injected as `ObjectProvider<T>` and resolved at invocation time (`.getIfAvailable()`), completely eliminating startup bean cycles!

```mermaid
flowchart LR
    TOOLS["tools.audit.ToolExecutionService"] -->|"depends on SPI"| SPI1["tools.audit.ToolExecutionHook"]
    TOOLS -->|"lazy ObjectProvider"| SPI2["tools.audit.ApprovalExecutionHook"]
    AGENT["agent.state.AgentToolExecutionHook"] -.->|"implements"| SPI1
    APPR["approval.service.ApprovalExecutionBridge"] -.->|"implements"| SPI2
```

**Same pattern for Verification**: `agent.verification.VerificationService` injects `List<WriteToolVerifier>` and dispatches via `verifier.supports(toolName)`—so adding a new verifier bean requires zero edits to `VerificationService`! See [VerificationService.java](../../src/main/java/com/bronx/ai/agent/verification/VerificationService.java#L26-L39).

---

## Pattern 2: Finite State Machine (FSM) + CAS + `@Version` Optimistic Locking

### How It's Implemented
1. **Enum-encoded transition graph**: [AgentRunState.java](../../src/main/java/com/bronx/ai/agent/domain/AgentRunState.java#L21-L34) defines `allowedTransitions()` directly on the enum:
   - `NEW -> {PLANNING, FAILED}`
   - `PLANNING -> {WAITING_APPROVAL, EXECUTING, FAILED}`
   - `WAITING_APPROVAL -> {EXECUTING, FAILED}`
   - `EXECUTING -> {VERIFYING, WAITING_APPROVAL, FAILED}`
   - `VERIFYING -> {COMPLETED, FAILED}`
   - `COMPLETED | FAILED -> {}` (terminal, immutable)
2. **Compare-And-Swap (CAS) Guard**: [AgentStateMachine.java](../../src/main/java/com/bronx/ai/agent/state/AgentStateMachine.java#L111-L157) provides `transitionExpected(runId, companyId, expectedState, targetState, ...)`. If another thread or recovery job already moved the run out of `expectedState`, it throws `ConcurrentCoordinationException` (`409 Conflict`).
3. **JPA `@Version` column**: `AiAgentRun` carries an optimistic lock version (`V2`), and [GlobalExceptionHandler.java](../../src/main/java/com/bronx/ai/common/web/GlobalExceptionHandler.java#L73-L82) translates `ObjectOptimisticLockingFailureException` cleanly into `409 Conflict`.

**Why this matters**: An agent run can **never** jump directly from `EXECUTING` to `COMPLETED` without passing through `VERIFYING`, and two concurrent `/approve` clicks can never both execute the same CRM mutation.

---

## Pattern 3: Spring AI Advisor & Exception-Abort Chain

### The Problem
By default, Spring AI's ReAct tool loop catches exceptions thrown inside `@Tool` methods and feeds the error message string back to the LLM so the LLM can "try again". That is catastrophic if:
- An **HITL Approval** is required (`ApprovalRequiredException`) — the LLM shouldn't keep retrying or hallucinating workarounds!
- A **Loop/Token Guard** tripped (`LoopGuardException`) — the run must stop immediately!
- A **Distributed Lock Conflict** occurred (`ConcurrentCoordinationException`).

### How It's Implemented
1. [AgentCheckpointAdvisor.java](../../src/main/java/com/bronx/ai/agent/orchestrator/AgentCheckpointAdvisor.java) implements Spring AI's `CallAdvisor` (`Ordered.HIGHEST_PRECEDENCE + 500`):
   - **Before LLM call**: calls `loopGuard.beforeLlmTurn()` and increments `ai_agent_runs.iteration_count`.
   - **After LLM call**: measures latency, extracts `Usage` tokens, persists `AiUsageRecord` via `UsageTrackingService`, and updates `loopGuard.recordLlmTokens(recordedTotal)`.
2. [AgentToolExecutionConfiguration.java](../../src/main/java/com/bronx/ai/agent/orchestrator/AgentToolExecutionConfiguration.java) registers a `ToolExecutionExceptionProcessor` bean configured with `.rethrowExceptions(List.of(ApprovalRequiredException.class, LoopGuardException.class, ConcurrentCoordinationException.class))`.
3. [ModelRoutingService.java](../../src/main/java/com/bronx/ai/provider/ModelRoutingService.java#L144-L155) wires that processor into `DefaultToolCallingManager` -> `ToolCallAdvisor.builder().toolCallingManager(...)` -> `ChatClient.builder(...)`.

> **Key Lesson**: Without passing `DefaultToolCallingManager` explicitly into `ToolCallAdvisor`, Spring AI's `ChatClient` does not automatically pick up your custom `ToolExecutionExceptionProcessor` bean!

---

## Pattern 4: Sealed Algebraic Result Envelopes (Java 25)

Instead of throwing raw runtime exceptions from CRM tools (which leak stack traces or confuse the LLM), every `@Tool` returns `ToolResult<T>` in [ToolResult.java](../../src/main/java/com/bronx/ai/tools/ToolResult.java):

```java
public sealed interface ToolResult<T>
    permits ToolResult.Success, ToolResult.Error, ToolResult.RetryableError, ToolResult.Unauthorized {
    String status();
    record Success<T>(T data, String executionId) implements ToolResult<T> { ... }
    record Error<T>(String code, String message, String executionId) implements ToolResult<T> { ... }
    record RetryableError<T>(String code, String message, boolean circuitOpen, String executionId) implements ToolResult<T> { ... }
    record Unauthorized<T>(String message, String executionId) implements ToolResult<T> { ... }
}
```

- **Prompt alignment**: `prompts/agent-system.st` instructs the LLM to *only* report a write succeeded when `status == "SUCCESS"`.
- **Same pattern** is used in [ApprovalExecutionHook.java](../../src/main/java/com/bronx/ai/tools/audit/ApprovalExecutionHook.java) via `sealed interface ApprovalGateOutcome permits Proceed, Approved`.

---

## Pattern 5: Strategy + Registry Dispatch

1. **LLM Provider Routing (`ModelRoutingService`)**:
   - Business/agent code only calls `modelRoutingService.openChatClient(companyId, advisors, toolCallbacks)`.
   - Resolution order inside [ModelRoutingService.java](../../src/main/java/com/bronx/ai/provider/ModelRoutingService.java#L90-L124):
     1. Tenant default row in `ai_model_configs` (`company_id = :companyId, purpose = 'CHAT', is_default = true, enabled = true`)
     2. Platform default row in `ai_model_configs` (`company_id IS NULL`)
     3. Fallback to [BronxAiProviderProperties.java](../../src/main/java/com/bronx/ai/provider/BronxAiProviderProperties.java) (`application.yml` / `.env`).
2. **Self-Registering Tool Registry ([ToolRegistry.java](../../src/main/java/com/bronx/ai/tools/ToolRegistry.java))**:
   - Spring injects `List<CrmToolModule>` (all 8 domain tool beans).
   - `ToolRegistry` builds `Map<String, ToolDescriptor>` and Spring AI's `MethodToolCallbackProvider`.
3. **Evaluation Strategy Map ([EvaluationRunnerService.java](../../src/main/java/com/bronx/ai/evaluation/service/EvaluationRunnerService.java#L69-L88))**:
   - Injects `List<FailureModeEvaluator>` (10 beans) into an `EnumMap<EvaluationCategory, FailureModeEvaluator>` and fails startup if two evaluators claim the same category.

---

## Pattern 6: ThreadLocal Context Holders + Virtual Thread Propagation

`crm-agent` uses focused `ThreadLocal` holders so cross-cutting state stays out of domain signatures and **never** lets an LLM parameter spoof identity:

| Holder | Stored Value | Cleared By |
|---|---|---|
| [TenantContextHolder.java](../../src/main/java/com/bronx/ai/security/TenantContextHolder.java) | `TenantContext(companyId, userId, email, permissions, ...)` | `BronxJwtAuthFilter` `finally` |
| [CallerTokenHolder.java](../../src/main/java/com/bronx/ai/security/CallerTokenHolder.java) | Raw caller Bearer JWT for forwarding to `crm` | `BronxJwtAuthFilter` `finally` |
| [CorrelationContextHolder.java](../../src/main/java/com/bronx/ai/observability/CorrelationContextHolder.java) | `traceId`, `companyId`, `userId`, `runId`, `conversationId` (+ SLF4J MDC sync) | `TraceCorrelationFilter` `finally` |
| [AgentRunContextHolder.java](../../src/main/java/com/bronx/ai/agent/state/AgentRunContextHolder.java) | Active `runId` + prior successful steps for replay | `AgentOrchestrator` `finally` |
| [LoopGuardContextHolder.java](../../src/main/java/com/bronx/ai/reliability/guard/LoopGuardContextHolder.java) | `RunBudgetTracker` (iterations, tool calls, tokens, deadline) | `AgentOrchestrator` `finally` |
| [ScopeContextHolder.java](../../src/main/java/com/bronx/ai/reliability/guard/ScopeContextHolder.java) | `ScopePolicyContext` (intent, allowed tool names) | `AgentOrchestrator` `finally` |

**Virtual Thread Propagation Gotcha**: When `POST /api/v1/agent/runs/stream` spawns a virtual thread in [AgentApplicationService.java](../../src/main/java/com/bronx/ai/agent/api/AgentApplicationService.java#L105-L120), `ThreadLocal` values do **not** automatically jump threads! `AgentApplicationService` explicitly captures `tenant`, `callerToken`, and `correlation` on the HTTP request thread, re-binds them inside `Thread.startVirtualThread(...)`, and clears them in `finally`.

---

## Pattern 7: Per-Domain Circuit Breaker + Guarded Retry

- [CrmCircuitBreaker.java](../../src/main/java/com/bronx/ai/reliability/CrmCircuitBreaker.java) maintains a `ConcurrentHashMap<String, DomainCircuit>` keyed by CRM domain (`order`, `invoice`, `payment`, `inventory`, `customer`, `product`, `report`, `identity`).
  - Why per-domain? If `crm`'s `/v1/reports` endpoint is slow or down, `order` and `customer` tools stay `CLOSED` and healthy!
  - `HALF_OPEN` synchronizes `halfOpenProbeInFlight` so only **one** probe request tests recovery at a time.
- [RetryPolicyGuard.java](../../src/main/java/com/bronx/ai/reliability/RetryPolicyGuard.java) only retries `TransientFailureException` (5xx, network, `429`, timeouts) when **either**:
  - `riskLevel == READ_ONLY`, **or**
  - A non-blank `Idempotency-Key` is present (never retries unkeyed writes!).

---

## Pattern 8: Distributed Lock + Atomic Lua Fencing

See [DistributedLockService.java](../../src/main/java/com/bronx/ai/reliability/lock/DistributedLockService.java):
- **Key Namespacing** ([TenantLockKey.java](../../src/main/java/com/bronx/ai/reliability/lock/TenantLockKey.java)): `ai:{companyId}:lock:{run|idempotency|resource}:...`.
- **Acquire**: Redis `SET key ownerUuid NX PX ttlMs`.
- **Same-thread reentrancy**: `THREAD_LEASES` counts nested acquires on the same thread (e.g., `AgentOrchestrator` holding a run lock while nested methods check it).
- **Safe Release via Lua Script**: Only deletes the key if `redis.call('get', KEYS[1]) == ARGV[1]` (prevents a slow thread whose TTL expired from accidentally deleting another thread's newly acquired lock!).
- **Java `try-with-resources`**: `LockLease implements AutoCloseable`, so locks are always released cleanly even on exceptions.
