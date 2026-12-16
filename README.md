# Bronx CRM AI Platform (`crm-ai-agent`)

Production-oriented, multi-tenant SaaS AI Agent platform built with **Java 25**, **Spring Boot 4.1.3**, **Spring AI 2.0.3**, **PostgreSQL 17 + pgvector**, **Flyway**, and **Redis 7.2**. It integrates with the Bronx CRM backend (`../crm`) over authorized REST APIs and streams verified responses to `../crm-dashboard` over Server-Sent Events (SSE).

> 📚 **System Documentation Portal**: For architecture diagrams, runtime SSE flows, Flyway ERD, security controls, and ADRs, see **[`docs/AgentFlow/1.README.md`](docs/AgentFlow/1.README.md)**, **[`docs/CHAT_STREAM_FULL_OPERATIONS.md`](docs/CHAT_STREAM_FULL_OPERATIONS.md)**, and **[`AGENTS.md`](AGENTS.md)**.

---

## 📑 Table of Contents

- [🚀 Features](#-features)
- [🛠️ Tech Stack](#️-tech-stack)
- [✅ Requirements](#-requirements)
- [📁 Project Structure](#-project-structure)
- [🚀 First-Time Setup (Local Development)](#-first-time-setup-local-development)
- [🧪 Running Tests](#-running-tests)
- [⚙️ Configuration (.env)](#️-configuration-env)
- [🔨 Build & Production Deployment](#-build--production-deployment)
- [🛠️ Troubleshooting & Support](#️-troubleshooting--support)

---

## 🚀 Features

- **Multi-Provider AI Routing (`com.bronx.ai.provider`)**: Single-source provider configuration (`bronx.ai.provider`) for **Google Gemini**, **OpenAI**, native **Anthropic Claude**, and optional **Ollama** (disabled by default), with tenant/platform overrides via `/api/v1/models` and pre-tool failover.
- **Global & Tenant-Isolated RAG (`com.bronx.ai.rag`)**: `pgvector` HNSW cosine similarity search across shared platform-global baselines (`company_id IS NULL`, managed by `SYSTEM_ADMIN`) and tenant-isolated company policies (`company_id = <tenant>`, overriding global rules for that company).
- **Khmer & Mixed Khmer+English Support**: Unicode NFC + zero-width normalization (`KhmerTextNormalizer`), Khmer-safe `coeng` chunking/overlap, script-aware token budgeting (`1.35`/char Khmer vs `0.25`/char ASCII), mixed Khmer+English intent routing, and bilingual prompt instructions preserving technical CRM terms (`SKU`, `VAT`, `Order`, `Invoice`, `DRAFT`, `PAID`, `VOID`).
- **Agent Orchestration & SSE Streaming (`com.bronx.ai.agent`)**: Java 25 virtual-thread SSE (`POST /api/v1/agent/runs/stream`), checkpointed steps (`ai_agent_steps`), crash recovery sweeps, and deterministic scope attenuation (`IntentClassifier` + `PlanValidator`).
- **Verified CRM Tools & HITL Approvals (`com.bronx.ai.tools`, `com.bronx.ai.approval`)**: 27 `@Tool` endpoints across 8 CRM domains, Redis distributed locks, retry/circuit-breaker wrappers, loop/token/time guards, human-in-the-loop approvals (`ai_approvals`), read-after-write verification, and immutable `ai_audit_logs`.
- **Fail-Closed Multi-Tenant Security (`com.bronx.ai.security`)**: Stateless RS256/RS512 JWT validation aligned with `../crm`, Redis `token_version` revocation checks, prompt-injection neutralization (`ContextValidator`), and RBAC enforcement before every tool call.

---

## 🛠️ Tech Stack

| Category | Technology |
|---|---|
| **Core** | Java 25, Spring Boot `4.1.3`, Spring AI `2.0.3`, Maven |
| **LLM Providers** | OpenAI (`spring-ai-starter-model-openai` for OpenAI & Gemini), Anthropic (`spring-ai-starter-model-anthropic`), optional Ollama (`spring-ai-starter-model-ollama`) |
| **Database & Vectors** | PostgreSQL 17 + `pgvector` (`HNSW` 768-dim cosine distance), `JdbcClient`, Spring Data JPA (Hibernate 7) |
| **Migrations** | Flyway (`V1`–`V7`) |
| **Caching & Locking** | Redis 7.2 (`SET NX PX` + Lua distributed locks, token revocation cache) |
| **Document Parsing** | Apache Tika (`spring-ai-tika-document-reader`) for PDF, DOCX, TXT, MD |
| **Observability** | Spring Boot Actuator (`/actuator/health`, `/actuator/info`), OpenTelemetry, structured MDC logging |
| **Testing** | JUnit 5, Mockito, AssertJ, Spring Security Test, Testcontainers (`pgvector/pgvector:pg17`, `redis:7.2-alpine`) |

---

## ✅ Requirements

| Tool | Version | Notes |
|---|---|---|
| **Java** | `25` | Amazon Corretto 25 or Eclipse Temurin 25 |
| **Maven** | `3.9+` | Or use the included `./mvnw` wrapper |
| **Docker** | `24+` | Must be running for local DB/Redis and Testcontainers |
| **Docker Compose** | `v2+` | Use `docker compose` (not `docker-compose`) |
| **Sibling Services *(Optional)*** | `../crm` (`:8090`), `../crm-dashboard` (`:4000`) | Required only for live CRM tool execution & JWT issuing |

---

## 📁 Project Structure

```text
crm-agent/
├── src/
│   ├── main/
│   │   ├── java/com/bronx/ai/
│   │   │   ├── CrmAiAgentApplication.java
│   │   │   ├── agent/          # Orchestrator, state machine, checkpoints, SSE, planner, verifiers
│   │   │   ├── approval/       # HITL approval workflow, risk escalation, expiration job
│   │   │   ├── audit/          # Append-only ai_audit_logs & /api/v1/audit-logs
│   │   │   ├── common/         # GlobalExceptionHandler, web config, KhmerTextNormalizer
│   │   │   ├── context/        # ContextBuilder, ContextCompressor, ContextValidator, TokenEstimator
│   │   │   ├── conversation/   # Multi-turn conversation threads & sliding memory windows
│   │   │   ├── evaluation/     # 10 failure-mode evaluators & regression suite runner
│   │   │   ├── memory/         # Long-term preferences, company notes & summaries
│   │   │   ├── observability/  # Trace correlation filter, usage/cost tracking (/api/v1/usage)
│   │   │   ├── provider/       # Multi-provider client registry, routing & /api/v1/models
│   │   │   ├── rag/            # Tika extraction, chunking, embeddings, pgvector store (/api/v1/documents)
│   │   │   ├── reliability/    # Distributed Redis locks, loop/scope guards, retry & circuit breaker
│   │   │   ├── security/       # Fail-closed SecurityConfig, RS256/RS512 JWT filter, ToolAuthorizationService
│   │   │   └── tools/          # BronxCrmClient REST client, 8 gates & 27 CRM @Tool definitions
│   │   └── resources/
│   │       ├── db/migration/   # Flyway V1..V7 SQL migrations
│   │       ├── evaluations/    # Failure-mode JSON evaluation dataset
│   │       ├── prompts/        # agent-system.st, rag-system.st, rag-user.st
│   │       ├── application.yml
│   │       ├── application-dev.yml
│   │       └── application-test.yml
│   └── test/
│       └── java/com/bronx/ai/   # Unit tests + Testcontainers PostgreSQL/Redis integration suites
├── docs/
│   ├── AgentFlow/              # Developer code-flow guides (1..5)
│   ├── concepts/               # Architecture deep dives & diagram viewer
│   ├── policies/               # Global baseline CRM policies (00..07 + README.md)
│   ├── ARCHITECTURE.md         # System & lifecycle diagrams
│   ├── CHAT_STREAM_FULL_OPERATIONS.md
│   ├── DATABASE.md             # 13-table ERD, pgvector HNSW, Flyway history
│   ├── DECISIONS.md            # ADRs (ADR-001..ADR-007)
│   ├── MEMORY.md               # Persistent project status & lessons learned
│   ├── ROADMAP.md              # Engineering milestones
│   └── SECURITY.md             # Security & tenant isolation spec
├── scripts/
│   └── sync-crm-database.sh    # Sync CRM tables/data snapshot into crm_ai_agent
├── Dockerfile                  # Multi-stage Temurin 25 production image
├── Dockerfile.postgres         # Custom pgvector/postgis Postgres 17 image
├── docker-compose.yml          # Local Postgres (54329), Redis (63799) & app stack
├── .env.example                # Environment variable template (never commit .env)
└── pom.xml
```

---

## 🚀 First-Time Setup (Local Development)

### 1. Copy the environment file

```bash
cp .env.example .env
```

Edit `.env` to set your AI provider key (`GEMINI_API_KEY`, `OPENAI_API_KEY`, or `ANTHROPIC_API_KEY`) and `JWT_PUBLIC_KEY`. Keep `OLLAMA_ENABLED=false` unless running Ollama locally or via Ollama Cloud. Never commit `.env`.

### 2. Start PostgreSQL (`pgvector`) and Redis

```bash
docker compose up -d postgres redis
```

Non-conflicting loopback ports (safe alongside `crm-postgres:54323` and `crm-redis:63790`):
- **PostgreSQL 17 + `pgvector`**: `127.0.0.1:54329` (DB: `crm_ai_agent`)
- **Redis 7.2**: `127.0.0.1:63799`
- **Spring Boot HTTP API**: `http://localhost:8095`

*(Optional)* Reload CRM reference tables into `crm_ai_agent`:

```bash
./scripts/sync-crm-database.sh
```

### 3. Start the Spring Boot application

```bash
./mvnw spring-boot:run -Dspring-boot.run.profiles=dev
```

Flyway runs `V1`–`V7` automatically on startup.

### 4. Verify health

```bash
curl -s http://localhost:8095/actuator/health | jq .
```

Expected response when PostgreSQL and Redis are healthy:

```json
{
  "status": "UP",
  "components": {
    "db": { "status": "UP" },
    "redis": { "status": "UP" }
  }
}
```

### 5. Seed global baseline policies *(Optional)*

Upload policies from [`docs/policies/`](docs/policies/README.md) with `?global=true` using a `ROLE_SYSTEM_ADMIN` JWT so all companies share them:

```bash
curl -X POST "http://localhost:8095/api/v1/documents/upload?global=true" \
  -H "Authorization: Bearer <SYSTEM_ADMIN_JWT>" \
  -F "file=@docs/policies/06-Warehouse-Imports-Supplier-Returns-And-Adjustments-Policy.md"
```

---

## 🧪 Running Tests

Run the full unit and Testcontainers integration test suite (**Docker daemon must be running**):

```bash
./mvnw clean test
```

Run an individual test suite:

```bash
./mvnw test -Dtest=RagPipelineIntegrationTest
```

> Verified baseline: **184 tests, 0 failures, 0 errors, 0 skipped**.

---

## ⚙️ Configuration (`.env`)

All provider credentials, model toggles, and RAG defaults are configured in [`application.yml`](src/main/resources/application.yml) and overridden via `.env` or runtime environment variables:

| Variable | Default | Description |
|---|---|---|
| `SPRING_PROFILES_ACTIVE` | `dev` | Active Spring profile (`dev`, `test`, or default prod baseline) |
| `APP_PORT` | `8095` | HTTP server port |
| `POSTGRES_DB` / `POSTGRES_USER` / `POSTGRES_PASSWORD` | `crm_ai_agent` / `crm_ai_user` / *(change in prod)* | PostgreSQL database credentials |
| `POSTGRES_HOST` / `POSTGRES_HOST_PORT` | `localhost` / `54329` | Postgres host and port |
| `REDIS_HOST` / `REDIS_HOST_PORT` / `REDIS_PASSWORD` | `localhost` / `63799` / *(change in prod)* | Redis host, port, and password |
| `AI_CHAT_PROVIDER` | `gemini` | Default chat provider (`gemini`, `openai`, `anthropic`, `ollama`) |
| `AI_FALLBACK_CHAT_PROVIDER` | `openai` | Optional chat failover provider used before tool side effects |
| `AI_EMBEDDING_PROVIDER` | `gemini` | Default embedding provider (`gemini`, `openai`, `ollama`) |
| `AI_EMBEDDING_DIMENSIONS` | `768` | Vector size (must match `pgvector` schema) |
| `GEMINI_ENABLED` / `GEMINI_API_KEY` | `true` / *(empty)* | Google Gemini toggle and API key |
| `OPENAI_ENABLED` / `OPENAI_API_KEY` | `true` / *(empty)* | OpenAI toggle and API key |
| `ANTHROPIC_ENABLED` / `ANTHROPIC_API_KEY` | `false` / *(empty)* | Native Anthropic Claude toggle and API key (chat only) |
| `OLLAMA_ENABLED` / `OLLAMA_BASE_URL` | `false` / `http://localhost:11434` | Optional Ollama toggle (`false` by default) and endpoint |
| `RAG_MIN_SIMILARITY` | `0.45` | Minimum cosine similarity (tuned for cross-lingual Khmer/English search) |
| `JWT_PUBLIC_KEY` / `JWT_ISSUER` | *(empty)* / `crm-app` | Base64 RSA public key & issuer matching `../crm` |
| `CRM_API_BASE_URL` | `http://localhost:8090/api` | Bronx CRM REST API base URL |

### Spring Profiles

| Profile | Config File | Key Behaviors |
|---|---|---|
| `dev` | `application-dev.yml` | Detailed health output, `DEBUG` logging for `com.bronx.ai`, Flyway `INFO` logs |
| `test` | `application-test.yml` | Testcontainers Postgres + Redis bindings, OTLP tracing disabled, test provider defaults |
| *(default / prod)* | `application.yml` | Production timeouts, UTC timestamps, strict fail-closed security, Flyway validation |

---

## 🔨 Build & Production Deployment

### Option A — Multi-Stage Docker Image (Recommended)

Build and run using [`Dockerfile`](Dockerfile) (Eclipse Temurin 25 JRE, non-root `app` user, UTC JVM timezone, built-in `/actuator/health` check):

```bash
docker build -t bronx/crm-ai-agent:latest .

docker run -d \
  --name crm-ai-agent \
  -p 8095:8095 \
  --env-file .env \
  -e SPRING_PROFILES_ACTIVE=prod \
  bronx/crm-ai-agent:latest
```

Or build and start the full Compose stack (`postgres`, `redis`, and `crm-ai-agent`):

```bash
docker compose --profile app up --build -d
```

### Option B — Executable Fat JAR

```bash
./mvnw -B -DskipTests clean package
java -Duser.timezone=UTC -jar target/crm-ai-agent-*.jar
```

### Production Checklist

- Provision **PostgreSQL 17** with `vector` (`pgvector`) + `pgcrypto` extensions and **Redis 7.2+**.
- Provide all secrets via runtime env / secret manager (`JWT_PUBLIC_KEY`, provider API keys, DB & Redis passwords).
- Configure liveness/readiness probes against `/actuator/health` and `/actuator/info`.
- Ensure all indexed `ai_document_chunks` share the same active embedding model (`gemini-embedding-001` or `text-embedding-3-small`, `768` dimensions).

---

## 🛠️ Troubleshooting & Support

### Quick Troubleshooting

| Issue | Check |
|---|---|
| `401 Unauthorized` on API calls | Verify `JWT_PUBLIC_KEY` and `JWT_ISSUER` in `.env` match `../crm` signing keys. |
| RAG search returns 0 chunks | Check `RAG_MIN_SIMILARITY` (`0.45`) and confirm existing chunks were embedded with the currently configured `AI_EMBEDDING_PROVIDER` (do not mix Ollama & Gemini vectors). |
| Provider disabled error (`OLLAMA` / `ANTHROPIC`) | Enable `OLLAMA_ENABLED=true` or `ANTHROPIC_ENABLED=true` in `.env` and supply credentials before routing to it. |
| Testcontainers fails on startup | Confirm Docker daemon is running (`docker ps`) and user has socket access. |

### Who Do I Ask for Help?

1. **Architecture, Runtime Flow & Operations**: Review [`docs/CHAT_STREAM_FULL_OPERATIONS.md`](docs/CHAT_STREAM_FULL_OPERATIONS.md), [`docs/MEMORY.md`](docs/MEMORY.md), and [`docs/DECISIONS.md`](docs/DECISIONS.md).
2. **Codebase Maintainers**: Check recent module contributors via `git log -n 10 --oneline` or contact the **Bronx CRM Platform Engineering** team channel.
3. **Sibling CRM / Dashboard Integration**: Check read-only reference repositories `../crm` (REST APIs, JWT issuer, domain rules) and `../crm-dashboard` (`lib/api/ai-agent.ts`, `components/ai/`).
