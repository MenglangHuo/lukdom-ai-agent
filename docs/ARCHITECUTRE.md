# System Architecture — Implemented Snapshot (Through Track 4 Evaluation Harness)

> Authoritative detailed architecture lives in [`../ARCHITECTURE.md`](../ARCHITECTURE.md). This document summarizes the **currently running modular-monolith architecture** across Phases 0–10 + Cross-Cutting Track 4 (`116/116` verified tests).

---

## 1. Completed Milestones

| Phase | Milestone | Status | Key Deliverables |
|---|---|---|---|
| **Phase 0** | Project Foundation | `COMPLETED` | Maven / Java 25 / Spring Boot `4.1.3` / Spring AI `2.0.3`, Flyway `V1` (`13` `ai_*` tables + cloned CRM schema), Docker Compose (`pgvector/pgvector:pg17`, `redis:7.2-alpine`), fail-closed Security, Ollama Cloud config, `PgVectorHealthIndicator` |
| **Project 01** | Context Failure (RAG & Context) | `COMPLETED` | RSA JWT auth (`BronxJwtAuthFilter`, `TenantContextHolder`), PDF/DOCX/TXT extraction (`TikaDocumentReader`), chunking, `768`-dim embeddings, tenant-filtered `pgvector` retrieval, `ContextValidator` + `ContextCompressor` + `ContextBuilder`, `/api/v1/documents` CRUD & `/search` |
| **Project 02** | Tool Failure (CRM Tools & Resilience) | `COMPLETED` | `BronxCrmClient` + `CallerTokenHolder`, `CrmCircuitBreaker`, `RetryPolicyGuard`, `ToolRegistry` (`17` `@Tool`s across 6 CRM domains), `ToolExecutionService` (`ai_tool_executions`), `/api/v1/tools` inspection API |
| **Project 03** | State Failure (Durable Agent Engine) | `COMPLETED` | Flyway `V2`, `ModelRoutingService` (`ChatClient` + `ToolCallingChatOptions`), `AgentStateMachine` (`NEW → PLANNING → EXECUTING → VERIFYING → COMPLETED \| FAILED`), `StepCheckpointService` (`ai_agent_steps`), `AgentOrchestrator`, `AgentCheckpointAdvisor`, `AgentToolExecutionHook` deterministic replay, `AgentRecoveryService`, `/api/v1/agent/runs` & `/resume` |
| **Project 04** | Memory Failure (History & Preferences) | `COMPLETED` | Flyway `V3`, `conversation` (`AiConversation`, `AiMessage`, `ConversationService`, rolling summaries, `/api/v1/conversations`), `memory` (`AiMemory`, `MemoryPolicyValidator` anti-staleness, `MemoryService` TTL + `<untrusted_memory>`, `/api/v1/memories`) |
| **Project 05** | Verification Failure (Read-After-Write) | `COMPLETED` | `agent.verification` (`VerificationService`, `WriteToolVerifier`, `OrderWriteVerifier`, `StructuredOutputValidator`, `VerificationOutcome`) integrated into `AgentOrchestrator.verifyAndCompleteRun` |
| **Project 06** | Permission Failure (RBAC, Revocation & Audit) | `COMPLETED` | `audit` (`AiAuditLog`, `AuditOutcome`, `AuditLogService`, `/api/v1/audit-logs`), `TokenRevocationService` (`token_version` Redis + DB), `ProblemSecurityHandler` (`401`/`403` `ProblemDetail`), `ToolAuthorizationService` wired into `ToolExecutionService` |
| **Project 07** | Looping (Budgets, Cycle Guard & Usage) | `COMPLETED` | `reliability.guard` (`ExecutionLoopGuard`, `RunBudgetTracker`, `LoopGuardProperties`, `LoopGuardException`), `observability` (`AiUsageRecord`, `UsageTrackingService`, `/api/v1/usage`) wired into `AgentCheckpointAdvisor`, `ToolExecutionService`, `AgentOrchestrator` |
| **Project 08** | Scope Drift (Intent & Allowlist Guards) | `COMPLETED` | `agent.planner` (`AgentIntent`, `IntentClassifier`, `AllowedToolPolicy`, `PlanValidator`, `AgentPlan`), `reliability.guard` (`ScopePolicyGuard`, `ScopePolicyContext`, `ScopeContextHolder`), `confirmScopeChange` confirmation escalation in `AgentOrchestrator` + `ToolExecutionService` |
| **Project 09** | Bad Escalation (HITL Approvals) | `COMPLETED` | Flyway `V4` (`chk_ai_approvals_no_self_decision`), `approval` (`RiskEscalationService`, `ApprovalExecutionBridge`, `ApprovalService`, `ApprovalExpirationJob`, `/api/v1/approvals`), `ApprovalExecutionHook` SPI, `AgentToolExecutionConfiguration` exception rethrow, `WAITING_APPROVAL` pause (`202 Accepted`) & `resumeApprovedRun(...)` |
| **Project 10** | Coordination Failure (Locks & Traces) | `COMPLETED` | Flyway `V5` (`trace_id` columns + indexes), `reliability.lock` (`DistributedLockService` Redis `SET NX PX` + Lua compare-and-delete, `TenantLockKey`, `ResourceLockKeyResolver`, `LockProperties`), `AgentStateMachine.transitionExpected(...)` CAS guard, `ConcurrentCoordinationException` (`409`), `StaleRunRecoveryJob`, `TraceCorrelationFilter` + `CorrelationContextHolder` + `logback-spring.xml` |
| **Track 4** | Automated AI Evaluation Harness | `COMPLETED` | Flyway `V6` (`ai_evaluations` company index), `evaluation` (`EvaluationDatasetLoader`, `evaluations/failure-modes-v1.json` 27 cases across all 10 failure modes, 10 `FailureModeEvaluator` beans, `EvaluationRunnerService`, `EvaluationController` `/api/v1/evaluations`) |

---

## 2. Domain-First Package Structure (`com.bronx.ai`)

```text
com.bronx.ai
├── common
│   ├── exception   # ResourceNotFoundException, DuplicateDocumentException, InvalidStateTransitionException, IdempotencyConflictException, ConcurrentCoordinationException
│   └── web         # GlobalExceptionHandler (RFC 7807 ProblemDetail)
├── audit           # AiAuditLog, AuditOutcome, AiAuditLogRepository, AuditLogService, api/{AuditLogController, AuditLogApplicationService, AuditLogDto}
├── approval        # api/{ApprovalController, ApprovalApplicationService, dto/*}, config/ApprovalProperties, domain/{AiApproval, ApprovalStatus, AiApprovalRepository}, service/{RiskEscalationService, ApprovalExecutionBridge, ApprovalService, ApprovalExpirationJob, ApprovalProposal}
├── security        # SecurityConfig, BronxJwtAuthFilter, TokenRevocationService, ProblemSecurityHandler, ToolAuthorizationService, JwtProperties, TenantContext, TenantContextHolder, CallerTokenHolder
├── provider        # BronxAiProviderProperties, OllamaProviderConfiguration, AiModelConfig, AiModelConfigRepository, ModelRoutingService
├── context         # ContextBuilder, ContextPolicy, ContextCompressor, ContextValidator, TokenEstimator
├── conversation    # api, domain/{AiConversation, AiMessage, repositories}, service/ConversationService
├── memory          # api, domain/{AiMemory, MemoryScope, AiMemoryRepository}, service/{MemoryProperties, MemoryPolicyValidator, MemoryService}
├── rag
│   ├── api         # DocumentController, DocumentApplicationService, dto/{IngestDocumentRequest, DocumentResponse, RagSearchRequest, RagSearchResponse}
│   ├── config      # RagProperties
│   ├── domain      # AiDocument, AiDocumentChunk, AiDocumentRepository, AiDocumentChunkRepository
│   ├── embedding   # EmbeddingService
│   ├── ingestion   # DocumentTextExtractor, ChunkingService, DocumentIngestionService
│   └── retrieval   # DocumentRetrievalService, DocumentVectorStore, RetrievedChunk
├── tools
│   ├── api         # ToolController, ToolApplicationService, dto/{ToolDescriptorDto, ToolExecutionDto}
│   ├── audit       # AiToolExecution, AiToolExecutionRepository, ToolExecutionService, ToolExecutionHook, ApprovalExecutionHook, AiAgentRunStub
│   ├── client      # CrmClientProperties, BronxCrmClient, CrmSearchQuery
│   ├── customer    # CustomerTools
│   ├── product     # ProductTools
│   ├── inventory   # InventoryTools
│   ├── order       # OrderTools
│   ├── invoice     # InvoiceTools
│   └── payment     # PaymentTools
├── agent
│   ├── api         # AgentController, AgentApplicationService, dto/{SubmitAgentRunRequest, AgentRunResponse, AgentStepDto}
│   ├── domain      # AgentRunState, AgentStepType, AgentStepStatus, AgentVerificationStatus, AiAgentRun, AiAgentStep, repositories
│   ├── planner     # AgentIntent, AgentPlan, IntentClassifier, AllowedToolPolicy, PlanValidator
│   ├── state       # AgentStateMachine, StepCheckpointService, AgentRunContext, AgentRunContextHolder, AgentToolExecutionHook
│   ├── verification# VerificationService, WriteToolVerifier, OrderWriteVerifier, StructuredOutputValidator, VerificationOutcome
│   └── orchestrator# AgentProperties, AgentToolExecutionConfiguration, AgentCheckpointAdvisor, AgentOrchestrator, AgentRecoveryService, StaleRunRecoveryJob
├── reliability     # ResilienceProperties, CrmCircuitBreaker, RetryPolicyGuard, guard/{ExecutionLoopGuard, RunBudgetTracker, LoopGuardProperties, LoopGuardException, LoopStopReason, LoopGuardContextHolder, ScopePolicyGuard, ScopePolicyContext, ScopeContextHolder}, lock/{LockProperties, TenantLockKey, DistributedLockService, ResourceLockKeyResolver}
├── observability   # PgVectorHealthIndicator, TraceCorrelationFilter, CorrelationContext, CorrelationContextHolder, AiUsageRecord, AiUsageRecordRepository, UsageTrackingService, api/{UsageController, UsageApplicationService, UsageRecordDto}
└── evaluation      # config/EvaluationProperties, domain/{AiEvaluation, AiEvaluationRepository, EvaluationCategory}, dataset/{EvaluationDataset, EvaluationTestCase, EvaluationDatasetLoader}, evaluator/{FailureModeEvaluator + 10 failure-mode evaluators}, service/EvaluationRunnerService, api/{EvaluationController, dto/*}
```

---

## 3. Dependency & Transaction Boundaries

```mermaid
flowchart TD
    subgraph API["1. Security & Thin REST Layer"]
        SEC["security: BronxJwtAuthFilter + TenantContextHolder"]
        API_RAG["rag.api: DocumentController / ApplicationService"]
        API_TOOL["tools.api: ToolController / ApplicationService"]
        API_AGENT["agent.api: AgentController / ApplicationService"]
    end

    subgraph CORE["2. Agent & Provider Core"]
        ORCH["agent.orchestrator: AgentOrchestrator + Recovery"]
        STATE["agent.state: StateMachine + StepCheckpointService"]
        PROV["provider: ModelRoutingService (ChatClient) + OllamaApi"]
    end

    subgraph CAP["3. Capabilities (RAG, Context, Tools)"]
        RAG["rag: Tika Extractor + Chunking + Embedding + DocumentVectorStore"]
        CTX["context: ContextValidator + Compressor + ContextBuilder"]
        TOOLS["tools: 17 @Tools + ToolExecutionService + Retry + CircuitBreaker"]
    end

    subgraph DATA["4. Data & External Boundaries"]
        PG[("crm_ai_agent (PG 17 + pgvector)")]
        CRM["Bronx CRM REST API (../crm)"]
    end

    SEC --> API_AGENT
    API_AGENT --> ORCH
    ORCH --> STATE
    ORCH --> PROV
    ORCH --> RAG
    ORCH --> CTX
    ORCH --> TOOLS
    STATE --> PG
    RAG --> PG
    TOOLS --> PG
    TOOLS --> CRM
```

Key architectural rules enforced in code:
1. **No Cyclic Dependencies**: `tools` never imports `agent`. Instead, `agent.state.AgentToolExecutionHook` implements `tools.audit.ToolExecutionHook`.
2. **Short Transaction Boundaries**: DB transactions (`TransactionTemplate`) wrap only state/step/audit row writes—never held open across `EmbeddingModel`, `ChatClient`, or `BronxCrmClient` HTTP calls.
3. **Server-Side Tenant Isolation**: `company_id` is always resolved from `TenantContextHolder` (verified RS512 JWT), never from LLM tool arguments or request bodies.
4. **Thin HTTP Layer**: Controllers (`DocumentController`, `ToolController`, `AgentController`) validate input DTOs and route to single application facades.
