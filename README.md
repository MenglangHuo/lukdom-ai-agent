# Bronx CRM AI Platform (`crm-ai-agent`)

Production-oriented, multi-tenant SaaS AI Agent platform built with **Java 25**, **Spring Boot 4.1.3**, **Spring AI 2.0.3**, **PostgreSQL 17 + pgvector**, **Flyway**, and **Redis 7.2**, integrating with the Bronx CRM backend (`../crm`) through authorized REST APIs.

## Quick Links

- [`AGENTS.md`](./AGENTS.md) — Authoritative engineering rules & workflow
- [`MEMORY.md`](./MEMORY.md) — Persistent project state, versions, and lessons learned
- [`ARCHITECTURE.md`](./ARCHITECTURE.md) — System, component, CRM, LLM, RAG, and agent lifecycle diagrams
- [`DATABASE.md`](./DATABASE.md) — ERD, table specs, `pgvector`, and Flyway migrations
- [`SECURITY.md`](./SECURITY.md) — Auth, multi-tenant isolation, RBAC, prompt injection, and approvals
- [`ROADMAP.md`](./ROADMAP.md) & [`TASKS.md`](./TASKS.md) — 10-project engineering roadmap & task tracker
- [`DECISIONS.md`](./DECISIONS.md) & [`REVIEW.md`](./REVIEW.md) — ADRs and code review log

## Prerequisites

- Java 25 (e.g., Amazon Corretto 25 or Eclipse Temurin 25)
- Apache Maven 3.9+
- Docker & Docker Compose v2+

## Local Development Setup

### 1. Create local environment file

```bash
cp .env.example .env
```

Edit `.env` to set `OLLAMA_API_KEY` (for Ollama Cloud) or point `OLLAMA_BASE_URL` to a local Ollama instance (`http://localhost:11434`). Never commit `.env`.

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

> Integration tests use Testcontainers (`pgvector/pgvector:pg17`) and require a running Docker daemon.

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

**Phase 0 — Project Foundation** is established. Business features will be delivered incrementally across Projects 01–10 (see [`ROADMAP.md`](./ROADMAP.md)).
# lukdom-ai-agent
