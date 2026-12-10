# TASKS.md — Actionable Engineering Task Tracker

Statuses: `TODO` | `IN_PROGRESS` | `BLOCKED` | `REVIEW` | `COMPLETED`

---

## Phase 0 — Project Foundation

### FND-01: Workspace & Environment Inspection
- **Status**: `COMPLETED`
- **Acceptance Criteria**:
  - [x] Verified directory contents, parent `.git` structure, existing `./ai/` Gradle stub, and sibling `../crm` integration context.
  - [x] Verified local Java 25, Maven 3.9+, Docker, and Docker Compose versions.
  - [x] Verified mutually compatible stable Spring Boot (`4.1.3`) and Spring AI (`2.0.3`) versions against official docs.

### FND-02: Persistent Project Documentation System
- **Status**: `COMPLETED`
- **Acceptance Criteria**:
  - [x] Create `AGENTS.md`, `AGENT.md`, `GEMINI.md`, `MEMORY.md`, `ROADMAP.md`, `TASKS.md`.
  - [x] Create `ARCHITECTURE.md` (with Mermaid system, component, dependency, CRM, LLM, RAG, and agent lifecycle diagrams).
  - [x] Create `DATABASE.md` (with Mermaid ERD, table definitions, indexes, tenant ownership, vector storage, migration history).
  - [x] Create `SECURITY.md`, `DECISIONS.md`, `REVIEW.md`, `README.md`.

### FND-03: Antigravity Rules, Skills, and Specialized Agents
- **Status**: `COMPLETED`
- **Acceptance Criteria**:
  - [x] Create `.agents/rules/` (`java-spring.md`, `ai-engineering.md`, `database.md`, `security.md`, `testing.md`, `documentation.md`) with valid Antigravity YAML frontmatter.
  - [x] Create `.agents/skills/` (`implement-module`, `code-review`, `agent-failure-testing`, `database-migration`) with `SKILL.md`.
  - [x] Create `.agents/agents/` (`architect.md`, `java-engineer.md`, `ai-engineer.md`, `security-reviewer.md`).

### FND-04: Technical Foundation & Infrastructure
- **Status**: `COMPLETED`
- **Acceptance Criteria**:
  - [x] Author Maven `pom.xml` (Java 25, Spring Boot `4.1.3`, Spring AI `2.0.3`, Flyway, PostgreSQL, Redis, Security, Actuator, OpenTelemetry, Testcontainers; no Lombok/MapStruct/LangChain4j).
  - [x] Create `com.bronx.ai` modular monolith package layout and minimal bootstrap classes (application entry point, security baseline, provider config properties, health indicator).
  - [x] Create `application.yml`, `application-dev.yml`, `application-test.yml`, `.env.example`, `.gitignore`, `Dockerfile`, `docker-compose.yml`.
  - [x] Create Flyway baseline migrations enabling `pgvector` and defining the 13 `ai_*` core tables with tenant indexes and constraints.

### FND-05: Foundation Verification
- **Status**: `COMPLETED`
- **Acceptance Criteria**:
  - [x] `mvn clean compile` succeeds cleanly.
  - [x] `mvn test` passes (`6/6` passed including Testcontainers PostgreSQL + `pgvector` + Redis + Flyway + Spring context + Security health check tests).
  - [x] Docker Compose starts PostgreSQL (`pgvector`), Redis, and verifies `vector` extension (`0.8.7`) and Redis connectivity (`PONG`).
  - [x] Live Spring Boot application starts against local Postgres + Redis, runs Flyway migrations, and `/actuator/health` responds `200 UP`.

### FND-06: Initial Architecture & Security Self-Review
- **Status**: `COMPLETED`
- **Acceptance Criteria**:
  - [x] Audit all generated files for contradictions, missing requirements, security gaps, and technical risks.
  - [x] Record findings in `REVIEW.md` and finalize `MEMORY.md` and `TASKS.md`.

---

## Upcoming Milestones (Do Not Start Until Foundation Approved)

### P01-00: Project 01 — Context Failure
- **Status**: `COMPLETED`
- **Acceptance Criteria**:
  - [x] `ContextBuilder`, `ContextPolicy`, `ContextCompressor`, `ContextValidator`, `TokenEstimator`, versioned prompt templates (`prompts/rag-system.st`, `prompts/rag-user.st`), token budgets.
  - [x] PDF/DOCX/TXT ingestion (`TikaDocumentReader`), chunking, embedding, admin-only CRUD + update replacement, tenant-filtered `pgvector` retrieval (`DocumentVectorStore`), REST API (`/api/v1/documents`), and `24/24` unit + Testcontainers integration/security/evaluation tests passing.

### P02-00: Project 02 — Tool Failure
- **Status**: `COMPLETED`
- **Acceptance Criteria**:
  - [x] Authorized CRM API client (`BronxCrmClient` with `CallerTokenHolder` + `Idempotency-Key`), typed tool registry (`ToolRegistry`, `CustomerTools`, `ProductTools`, `InventoryTools`, `OrderTools`, `InvoiceTools`, `PaymentTools`), resilience (`CrmCircuitBreaker`, `RetryPolicyGuard`, timeouts), execution logging (`AiToolExecution`, `ToolExecutionService`), and `32/32` passing tests.

### P03-00: Project 03 — State Failure
- **Status**: `COMPLETED`
- **Acceptance Criteria**:
  - [x] Persistent state machine (`AgentStateMachine`, `AiAgentRun` with `@Version`), monotonic execution checkpoints (`StepCheckpointService`, `AiAgentStep`), tenant-scoped idempotency keys + conflict checks, `ModelRoutingService` + Spring AI `ChatClient` + `AgentCheckpointAdvisor`, `AgentToolExecutionHook` with deterministic replay, crash recovery (`AgentRecoveryService`), `/api/v1/agent/runs` API, and `40/40` passing tests.

### P04-00: Project 04 — Memory Failure
- **Status**: `COMPLETED`
- **Acceptance Criteria**:
  - [x] Short-term working history + rolling `CONVERSATION_SUMMARY` (`ConversationService`, `/api/v1/conversations`), user-preference & admin-only company memory with upsert replacement, TTL expiration, anti-staleness validator (`MemoryPolicyValidator`), `<untrusted_memory>` framing (`ContextBuilder`), strict `(company_id, user_id)` isolation (`/api/v1/memories`), and `46/46` passing tests.

### P05-00: Project 05 — Verification Failure
- **Status**: `COMPLETED`
- **Acceptance Criteria**:
  - [x] `VerificationService`, `WriteToolVerifier`, `OrderWriteVerifier` (read-after-write CRM `GET /v1/orders/{id}` outside TX + tenant/customer/items/status invariant checks + fail-closed missing verifier handling), `StructuredOutputValidator` (blank-answer guard + Jackson 3/Bean Validation JSON validator), `AgentOrchestrator` integration, and `58/58` passing tests.

### P06-00: Project 06 — Permission Failure
- **Status**: `COMPLETED`
- **Acceptance Criteria**:
  - [x] RSA JWT `token_version` revocation (`TokenRevocationService`), RFC 7807 `401`/`403` security handlers (`ProblemSecurityHandler`), pre-execution RBAC gate (`ToolAuthorizationService` wired in `ToolExecutionService`), append-only scrubbed `ai_audit_logs` (`AuditLogService` + admin-only `GET /api/v1/audit-logs`), negative RBAC/IDOR tests, and `66/66` passing tests.

### P07-00: Project 07 — Looping
- **Status**: `COMPLETED`
- **Acceptance Criteria**:
  - [x] `ExecutionLoopGuard` + `RunBudgetTracker` (`maxToolIterations`, `maxToolCallsPerRun`, canonical sorted-JSON SHA-256 `maxDuplicateCalls`, `maxTokenBudgetPerRun`, wall-clock `maxRunDurationSeconds`), `AgentCheckpointAdvisor` & `ToolExecutionService` integration (`CANCELLED` executions + `LOOP_GUARD_TRIGGERED` audit + `FAILED` explainable termination), `UsageTrackingService` (`ai_usage_records` + `GET /api/v1/usage`), and `73/73` passing tests.

### P08-00: Project 08 — Scope Drift
- **Status**: `COMPLETED`
- **Acceptance Criteria**:
  - [x] Deterministic `IntentClassifier` + `AgentIntent` + `AgentPlan`, capability attenuation (`AllowedToolPolicy`), fail-closed `PlanValidator`, explicit `confirmScopeChange` confirmation escalation (`SCOPE_ESCALATION_CONFIRMATION_REQUIRED`), runtime `ScopePolicyGuard` inside `ToolExecutionService` (`SCOPE_DRIFT_BLOCKED` / `DENIED`), and `83/83` passing tests (`IntentClassifierAndPlanValidatorTest`, `ScopePolicyGuardTest`, `ScopeDriftIntegrationTest`).

### P09-00: Project 09 — Bad Escalation
- **Status**: `COMPLETED` (`95/95` tests passing; `RiskEscalationServiceTest`, `ApprovalServiceTest`, `ApprovalWorkflowIntegrationTest`)
- **Acceptance Criteria**:
  - [x] Risk & confidence scoring (`RiskEscalationService`, `ApprovalProperties`), HITL pause-and-resume (`WAITING_APPROVAL` + `202 Accepted` + `resumeApprovedRun`), approval workflow (`ai_approvals`, `/api/v1/approvals`), expiration sweeper (`ApprovalExpirationJob`), rejection/cancellation, and DB + service no-self-approval (`V4__approval_separation_of_duties.sql` + `ApprovalService`).

### P10-00: Project 10 — Coordination Failure
- **Status**: `COMPLETED` (`108/108` tests passing; `DistributedLockServiceTest`, `TraceCorrelationFilterTest`, `AgentStateMachineConcurrencyTest`, `CoordinationFailureIntegrationTest`)
- **Acceptance Criteria**:
  - [x] Orchestrator shared state + expected-state CAS guards (`AgentStateMachine`), tenant-scoped Redis distributed locks + Lua compare-and-delete (`DistributedLockService`, `TenantLockKey`, `ResourceLockKeyResolver`), duplicate idempotency/approval/entity lock fencing (`409 Conflict` + `COORDINATION_LOCK_CONFLICT` audit), scheduled `StaleRunRecoveryJob`, and end-to-end `V5` `traceId` / MDC propagation (`TraceCorrelationFilter`, `CorrelationContextHolder`, `logback-spring.xml`).

### EVAL-01: Cross-Cutting Track 4 — Automated AI Evaluation Harness
- **Status**: `COMPLETED` (`116/116` tests passing; `EvaluationDatasetLoaderTest`, `EvaluationRunnerServiceTest`, `EvaluationIntegrationTest`)
- **Acceptance Criteria**:
  - [x] Flyway `V6__evaluation_company_index.sql` + `AiEvaluation` (`ai_evaluations`) + strictly `company_id`-scoped `AiEvaluationRepository` + `EvaluationProperties`.
  - [x] Path-traversal-safe `EvaluationDatasetLoader` + versioned 27-case `evaluations/failure-modes-v1.json` regression dataset covering all 10 `EvaluationCategory`s (`CONTEXT_RAG_INJECTION`, `TOOL_FAILURE_RESILIENCE`, `STATE_MACHINE_REPLAY`, `MEMORY_POLICY_ISOLATION`, `VERIFICATION_OUTPUT`, `PERMISSION_RBAC`, `LOOP_BUDGET_GUARD`, `SCOPE_DRIFT_PLANNER`, `APPROVAL_ESCALATION`, `COORDINATION_LOCK_ISOLATION`).
  - [x] 10 deterministic `FailureModeEvaluator` beans wired against real production validators/guards (with isolated circuit-breaker/audit recorders), `EvaluationRunnerService` (fail-closed `EVALUATION:RUN`/`EVALUATION:READ` RBAC + `ai_audit_logs`), REST API (`POST /api/v1/evaluations/run`, `GET /api/v1/evaluations`, `GET /api/v1/evaluations/summary`), and Testcontainers PG17 + Redis tenant-isolation verification.
