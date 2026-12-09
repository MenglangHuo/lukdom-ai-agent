# SECURITY.md — Security, Tenant Isolation & Governance

## 1. Security Posture Summary

`crm-ai-agent` operates in a multi-tenant SaaS environment integrated with Bronx CRM (`../crm`). Security is enforced server-side across every layer; the LLM is treated as an **untrusted reasoning component**, never as a security principal.

### Phase 0 (Foundation) Implemented Controls
- Stateless Spring Security filter chain (`SessionCreationPolicy.STATELESS`, CSRF disabled for token APIs, form login & HTTP Basic disabled).
- Fail-closed access policy: only `/actuator/health`, `/actuator/health/**`, and `/actuator/info` are publicly accessible for container liveness/readiness probes; all other routes require authentication.
- No hardcoded secrets in source code or YAML; all credentials injected via environment variables.
- Loopback-bound local Docker ports (`127.0.0.1:54329` for PostgreSQL, `127.0.0.1:63799` for Redis).

### Planned Production Controls (Projects 01–10, with Project 06 as dedicated RBAC milestone)

## 2. Authentication

- Aligns with Bronx CRM's **RS256 asymmetric JWT** model (`../crm/SECURITY_FLOW.md`):
  - `crm-ai-agent` verifies JWT signatures using Bronx CRM's public key (`JWT_PUBLIC_KEY`) and validates `iss`, `exp`, and principal claims (`user_id`, `company_id`, `token_version`, roles/permissions).
  - Never accepts unauthenticated `X-Company-Id` or `X-User-Id` headers in production.
  - Supports revocation alignment with CRM `token_version` security stamps (via Redis or CRM verification).

## 3. Multi-Tenant Isolation

- Every authenticated request establishes an immutable request-scoped `TenantContext(companyId, userId, principalType, permissions)`.
- Every repository query, `pgvector` similarity search, Redis cache key (`ai:{companyId}:...`), conversation lookup, memory retrieval, approval query, and CRM tool call **must** scope by `TenantContext.companyId()`.
- Cross-tenant access attempts return `403 Forbidden` or `404 Not Found` (preventing resource existence enumeration) and write an `ai_audit_logs` security event.
- Model-supplied `company_id` parameters are ignored or rejected; tenant identity is injected exclusively by server-side code.

## 4. Tool-Level Authorization & RBAC

- Every CRM tool declares:
  - Required CRM permission(s) (aligned with Bronx CRM `@RequiresPermission`).
  - Action risk level (`READ_ONLY`, `LOW_RISK_WRITE`, `HIGH_RISK_WRITE`, `FINANCIAL_MUTATION`).
- `ToolAuthorizationService` enforces permission checks **before** any tool executes.
- Downstream CRM API calls propagate the authenticated caller's JWT so Bronx CRM enforces its own RBAC and entity-level ownership checks as a second line of defense.

## 5. Prompt Injection & Untrusted Document Defense

- All retrieved RAG chunks, CRM free-text fields (customer notes, product descriptions), and tool outputs are wrapped as **untrusted data** with explicit boundary delimiters in prompt templates—never merged into system instructions.
- `ContextValidator` strips/flags obvious instruction-override attempts and enforces source attribution.
- Output validation ensures structured responses conform to typed schemas and cannot smuggle unauthorized tool calls or internal system prompts.

## 6. Human-in-the-Loop Approval (Project 09)

- High-risk operations (e.g., issuing/voiding invoices, recording payments, large discounts, bulk order mutations) transition the agent run to `WAITING_APPROVAL` and create an `ai_approvals` record with an expiration timestamp (`expires_at`).
- Only an authorized human user in the same `company_id` with approval permission can approve or reject.
- An AI agent run can **never** approve its own pending action; the approval API verifies an independent authenticated human session.

## 7. Data Privacy & Secrets Protection

- Never log raw JWTs, API keys (`OLLAMA_API_KEY`, `OPENAI_API_KEY`, etc.), database passwords, or sensitive customer PII (emails, phone numbers, tax IDs, payment details).
- Apply data minimization before sending CRM records to external LLM providers: project only required fields, never entire database rows.
- Mask sensitive fields in `ai_tool_executions` and `ai_audit_logs` payloads.
- Never commit `.env`, private keys, or credentials to version control.

## 8. Audit Logging

- `ai_audit_logs` records all security-relevant and sensitive operational events:
  - Authentication/authorization denials and cross-tenant block events.
  - Sensitive CRM write tool invocations and verification outcomes.
  - Approval requests, approvals, rejections, expirations, and cancellations.
  - Model configuration and tenant policy changes.
- Audit records are append-only at the application layer and carry `company_id`, `actor_user_id`, `run_id`, `event_type`, `outcome`, and UTC `created_at`.
