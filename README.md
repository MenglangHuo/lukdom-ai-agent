# Bronx CRM AI Platform (`crm-ai-agent`)

Production-oriented, multi-tenant SaaS AI Agent platform built with **Java 25**, **Spring Boot 4.1.3**, **Spring AI 2.0.3**, **PostgreSQL 17 + pgvector**, **Flyway**, and **Redis 7.2**, integrating with the Bronx CRM backend (`../crm`) through authorized REST APIs.

## Quick Links

- [`AGENTS.md`](./AGENTS.md) — Authoritative engineering rules & workflow
- [`docs/AgentFlow/`](./docs/AgentFlow/1.README.md) — Code-first runtime flow guides (`1`–`5`: orchestration/SSE, RAG, tool calling, memory/schema)
- [`docs/ARCHITECTURE.md`](./docs/ARCHITECTURE.md) — System, component, CRM, LLM, RAG, and agent lifecycle diagrams
- [`docs/DATABASE.md`](./docs/DATABASE.md) — ERD, table specs, `pgvector`, and Flyway migrations
- [`docs/SECURITY.md`](./docs/SECURITY.md) — Auth, multi-tenant isolation, RBAC, prompt injection, and approvals
- [`docs/DECISIONS.md`](./docs/DECISIONS.md) & [`docs/ROADMAP.md`](./docs/ROADMAP.md) — ADRs and 10-project engineering roadmap
- [`docs/MEMORY.md`](./docs/MEMORY.md) & [`docs/REVIEW.md`](./docs/REVIEW.md) — Persistent project state and engineering review log

## Prerequisites

- Java 25 (e.g., Amazon Corretto 25 or Eclipse Temurin 25)
- Apache Maven 3.9+
- Docker & Docker Compose v2+

## Local Development Setup

### 1. Create local environment file

```bash
cp .env.example .env
```

Edit `.env` to set `OLLAMA_API_KEY` (or `OPENAI_API_KEY` for Gemini/OpenAI-compatible providers) and `JWT_PUBLIC_KEY`. Never commit `.env`.

### 2. Start PostgreSQL (`pgvector`) and Redis

```bash
docker compose up -d postgres redis
```

Default loopback host ports (chosen to avoid collisions with sibling `../crm`):
- PostgreSQL 17 + `pgvector`: `127.0.0.1:54329` (DB: `crm_ai_agent`)
- Redis 7.2: `127.0.0.1:63799`
- Spring Boot App: `http://localhost:8095`

### 3. Build & Run Tests

```bash
mvn clean test
```

> Integration tests use Testcontainers (`pgvector/pgvector:pg17` and `redis:7.2-alpine`) and require a running Docker daemon.

### 4. Run Application Locally (`dev` profile)

```bash
mvn spring-boot:run -Dspring-boot.run.profiles=dev
```

### 5. Verify Health Endpoint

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

### 6. Run Full Stack in Docker (Optional)

```bash
docker compose --profile app up --build -d
```

## Current Status

Phase 0 through Project 10, Cross-Cutting Track 4 (AI Evaluation Harness), Dashboard SSE Streaming, and Daily CRM Write Verifiers are implemented and verified (`164/164` tests passing; see [`docs/MEMORY.md`](./docs/MEMORY.md) and [`docs/ROADMAP.md`](./docs/ROADMAP.md)).
