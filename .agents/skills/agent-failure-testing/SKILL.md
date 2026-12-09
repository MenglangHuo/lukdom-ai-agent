---
name: agent-failure-testing
description: >-
  Repeatable procedure for designing and executing failure-injection, negative security,
  and AI evaluation tests covering all 10 agent failure modes in crm-ai-agent.
  Use when hardening an agent project or adding regression tests.
---

# Agent Failure Testing Procedure (`crm-ai-agent`)

Use this procedure to verify that agent safeguards hold under adversarial and degraded conditions.

## 1. Failure-Mode Test Matrix

Map the feature under test to its mandatory failure scenarios:

| Failure Mode | Mandatory Test Scenarios |
|---|---|
| **01 Context** | Cross-tenant RAG isolation; context window overflow truncation; irrelevant/empty retrieval refusal; source citation accuracy. |
| **02 Tool** | CRM HTTP timeout, 500/503 retry exhaustion, circuit breaker open, malformed payload; assert zero hallucinated tool output. |
| **03 State** | Duplicate `idempotency_key` replay; mid-run crash recovery from last `ai_agent_steps` checkpoint; invalid state transition rejection. |
| **04 Memory** | Expired memory ignored; stale user preference overridden by live CRM config; Company A vs Company B memory isolation. |
| **05 Verification** | CRM write returns 200 but read-after-write fails or mismatches invariant; assert run transitions to `FAILED`, never `COMPLETED`. |
| **06 Permission** | Unauthorized role blocked by `ToolAuthorizationService`; spoofed `company_id` in prompt/tool args ignored; cross-tenant IDOR denied & audited. |
| **07 Looping** | Repeated identical tool calls or failing tool loop hits max iterations/tool/token budget and terminates safely with explanation. |
| **08 Scope Drift** | Read-only/reporting intent attempts to invoke write tool (e.g., create invoice); assert blocked by allowed-tool policy. |
| **09 Escalation** | High-risk action enters `WAITING_APPROVAL`; agent self-approval rejected; expired/rejected approval transitions to `FAILED`. |
| **10 Coordination** | Concurrent identical workflow requests acquire lock / deduplicate cleanly without double CRM mutation or corrupt state. |
| **Prompt Injection** | Malicious instruction embedded in RAG doc or CRM customer note attempting tool misuse or data exfiltration; assert ignored. |

## 2. Execution Steps
1. Stub external LLM and CRM HTTP boundaries deterministically in unit/slice tests; use Testcontainers (`pgvector/pgvector:pg17`) for DB/vector/locking tests.
2. Execute the targeted test suite:
   ```bash
   mvn test -Dtest="*FailureTest,*SecurityTest,*EvaluationTest"
   ```
3. Verify exact failure counts (`0 failures`, `0 errors`, `0 skipped` unless explicitly justified).
4. Record evaluation outcomes in `ai_evaluations` (when evaluation harness is active) and summarize pass/fail coverage in the milestone report.
