---
trigger: glob
globs: "**/db/migration/**, **/*Repository.java, **/*Entity.java, docs/DATABASE.md"
description: "PostgreSQL 17, pgvector, JPA, Flyway migration, indexing, and tenant isolation database rules."
---

# Database & Persistence Rules (`crm-ai-agent`)

## Database Ownership & CRM Separation
- `crm_ai_agent` (PostgreSQL 17 + `pgvector`) owns all `ai_*` operational tables via Flyway.
- Bronx CRM's database (`crm_app` in `../crm`) remains the sole authoritative database for business entities (customers, products, inventory, orders, invoices, payments, warehouses). Never run runtime SQL against `crm_app`; integrate via authorized CRM REST APIs.
- If an offline read-only CRM schema/data clone is ever required for local testing or schema alignment, provision it in an isolated non-runtime scratch database—never mix CRM business tables into AI runtime migrations or grant LLMs SQL access.

## Flyway & Schema Discipline
- Flyway manages 100% of DDL (`src/main/resources/db/migration/V{N}__{description}.sql`).
- Never modify an already-applied migration; create a new versioned migration.
- Hibernate runs with `spring.jpa.hibernate.ddl-auto=validate`; Spring AI vector store auto-schema initialization must stay `false`.
- Persist all timestamps as `TIMESTAMPTZ` in UTC (`DEFAULT now()`).

## Multi-Tenant Ownership & Indexing
- Every tenant-owned table must include `company_id BIGINT NOT NULL` (matching Bronx CRM `companies.id`).
- Lead composite indexes with `company_id` based on actual query predicates (e.g., `(company_id, created_at DESC)`).
- Every repository query for tenant-owned data must filter by `company_id` sourced from server-side `TenantContext`.
- Avoid N+1 queries: use explicit fetch joins, entity graphs, or DTO projections; keep `@ManyToOne`/`@OneToMany` lazy by default.

## pgvector Rules
- Enable `CREATE EXTENSION IF NOT EXISTS vector;` in Flyway migrations.
- Index embedding columns with HNSW (`vector_cosine_ops`) and pair vector searches with `company_id` tenant filters.
- Document every schema change in `docs/DATABASE.md` in the same task.
