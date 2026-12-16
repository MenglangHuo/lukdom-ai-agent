---
name: database-migration
description: >-
  Repeatable procedure for authoring, validating, testing, and documenting Flyway
  PostgreSQL and pgvector schema migrations in crm-ai-agent.
  Use whenever creating or altering tables, columns, constraints, extensions, or indexes.
---

# Database Migration Procedure (`crm-ai-agent`)

## 1. Pre-Flight Checks
1. Inspect `src/main/resources/db/migration/` to find the highest existing `V{N}__*.sql` version number.
2. Never edit an already-applied migration file. Always create `V{N+1}__{snake_case_description}.sql`.
3. Confirm whether the table is tenant-owned (`company_id BIGINT NOT NULL`) or platform-wide (`company_id BIGINT NULL` with explicit justification).

## 2. Authoring Standards
- Use `UUID` primary keys (`DEFAULT gen_random_uuid()` or application-generated UUIDs).
- Use `TIMESTAMPTZ NOT NULL DEFAULT now()` for all UTC timestamps.
- Add explicit `CHECK` constraints for status/enum columns and `FOREIGN KEY` constraints with intentional `ON DELETE` rules.
- Add composite indexes leading with `company_id` for all tenant-scoped query patterns.
- For `pgvector` columns, ensure `CREATE EXTENSION IF NOT EXISTS vector;` exists and add an HNSW index (`vector_cosine_ops`) where similarity search is required.
- Avoid long-locking operations on existing production tables without an expand-and-contract plan.

## 3. Verification Steps
1. Run Testcontainers integration tests to execute Flyway migrations against real PostgreSQL 17 + `pgvector` and validate JPA mappings (`spring.jpa.hibernate.ddl-auto=validate`):
   ```bash
   mvn test -Dtest="*Migration*Test,*Application*Test"
   ```
2. Verify against local Docker Compose PostgreSQL if running (`docker compose up -d postgres`).
3. Confirm `flyway_schema_history` records `success = true` with zero checksum mismatches.

## 4. Documentation Update
Update `docs/DATABASE.md` in the same task:
- Mermaid ERD
- Table specification, constraints, and indexes
- Migration History table
