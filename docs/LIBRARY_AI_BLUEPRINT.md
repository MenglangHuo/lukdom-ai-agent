# LIBRARY_AI_BLUEPRINT.md — Library AI Agent & Book Recommendation System Blueprint

> **Purpose**: A portable architecture, feature, flow, and phased implementation blueprint for building an **AI Library Assistant & Book Recommendation Platform** (`RAG + Tool Calling + Hybrid Recommendation + Memory + Verification`), derived directly from the verified production patterns implemented in [`crm-ai-agent`](../README.md).
>
> **Target Use Case**: Readers describe what they want to read in natural language — e.g., *"a novel mixed with history, easy to read"*, *"science + sci-fi like Project Hail Mary"*, or *"books for a weekend trip"* — and the AI blends semantic vector search, genre/facet filtering, reader preferences, and live branch availability tools to recommend **top grounded books** and optionally place holds/reservations.

---

## 1. Reusable Foundation from `crm-ai-agent` (Implemented Baseline)

All core AI platform infrastructure in `crm-ai-agent` (`Java 25`, `Spring Boot 4.1.3`, `Spring AI 2.0.3`, `PostgreSQL 17 + pgvector`, `Redis 7.2`, `175/175` passing tests) transfers directly to a Library AI platform with domain adaptation:

| Existing `crm-ai-agent` Module | Implemented Capabilities | How It Maps to the Library System |
|---|---|---|
| **`provider`** | Unified multi-provider routing (`Gemini`, `OpenAI`, `Anthropic`, optional `Ollama`), per-tenant/platform overrides (`ai_model_configs`), `/api/v1/models`, fallback routing, Gemini `/embeddings` `usage` normalizer, sync+async client wiring | **Reuse as-is** (`Gemini` or `OpenAI` for chat + `768`-dim embeddings; separate chat vs. embedding model routing) |
| **`rag`** | Tika extraction (PDF/DOCX/TXT/MD), sliding-window [`ChunkingService`](../src/main/java/com/bronx/ai/rag/service/ChunkingService.java) (`1200` chars / `120` overlap), [`EmbeddingService`](../src/main/java/com/bronx/ai/rag/service/EmbeddingService.java) (batch=8, `768` dims), split `TX1`/`TX2` ingestion, SHA-256 dedup, [`DocumentVectorStore`](../src/main/java/com/bronx/ai/rag/service/DocumentVectorStore.java) (`pgvector` HNSW cosine search) | **Reuse** for library policies/FAQs/guides **+ extend** with a dedicated hybrid `ai_book_index` vector + facet table for catalog recommendations |
| **`context`** | [`ContextBuilder`](../src/main/java/com/bronx/ai/context/service/ContextBuilder.java), [`ContextValidator`](../src/main/java/com/bronx/ai/context/service/ContextValidator.java) (prompt-injection scanner + XML boundary escaping), [`ContextCompressor`](../src/main/java/com/bronx/ai/context/service/ContextCompressor.java), token budgets, versioned `.st` prompts | **Reuse** to frame untrusted book synopses, user reviews, and policy chunks safely inside `<untrusted_context>` |
| **`agent`** | [`AgentOrchestrator`](../src/main/java/com/bronx/ai/agent/service/AgentOrchestrator.java), [`AgentStateMachine`](../src/main/java/com/bronx/ai/agent/service/AgentStateMachine.java), [`StepCheckpointService`](../src/main/java/com/bronx/ai/agent/service/StepCheckpointService.java), [`IntentClassifier`](../src/main/java/com/bronx/ai/agent/service/planner/IntentClassifier.java), [`AllowedToolPolicy`](../src/main/java/com/bronx/ai/agent/service/planner/AllowedToolPolicy.java), [`AgentRunStreamBroker`](../src/main/java/com/bronx/ai/agent/service/AgentRunStreamBroker.java) (SSE), [`EntityReferenceExtractor`](../src/main/java/com/bronx/ai/agent/service/context/EntityReferenceExtractor.java), [`VerificationService`](../src/main/java/com/bronx/ai/agent/service/verification/VerificationService.java) | **Adapt** intents (`BOOK_RECOMMENDATION`, `CATALOG_SEARCH`, `POLICY_QA`, `HOLD_MUTATION`), add recommendation reranking, and emit clickable `book` / `author` / `hold` UI cards |
| **`tools`** | `@Tool` registry, [`ToolExecutionService`](../src/main/java/com/bronx/ai/tools/service/ToolExecutionService.java) (validation, RBAC, scope, locks, retries, circuit breaker, audit), typed REST client (`RestClient` + JWT propagation) | **Replace CRM tools** with Library REST tools (`searchCatalog`, `checkCopyAvailability`, `getMemberHistory`, `placeHold`, `renewLoan`, etc.) |
| **`memory` & `conversation`** | Multi-turn `ai_conversations` / `ai_messages` sliding window + rolling summaries; `ai_memories` (`USER_PREFERENCE`, `COMPANY`/`LIBRARY`, `CONVERSATION_SUMMARY`) with TTL & anti-staleness [`MemoryPolicyValidator`](../src/main/java/com/bronx/ai/memory/service/MemoryPolicyValidator.java) | **Reuse** to remember favorite genres, authors, formats (e-book vs. print), and reading level while blocking stale copy counts/due dates |
| **`security` & `audit`** | Fail-closed stateless RS256/RS512 JWT filter, `token_version` Redis revocation, `TenantContext`, `ToolAuthorizationService`, `TargetUserScoped` cross-user guard, append-only `ai_audit_logs` | **Reuse** (`library_id` / `branch_id` + `member_id` isolation; members cannot inspect other members' borrow history or place holds for others unless librarian/admin) |
| **`reliability` & `approval`** | [`ExecutionLoopGuard`](../src/main/java/com/bronx/ai/reliability/service/ExecutionLoopGuard.java) (max iterations/tool calls/tokens/timeout + duplicate-call SHA-256 guard), [`ScopePolicyGuard`](../src/main/java/com/bronx/ai/reliability/service/ScopePolicyGuard.java), [`DistributedLockService`](../src/main/java/com/bronx/ai/reliability/service/DistributedLockService.java) (Redis), HITL `ai_approvals` | **Reuse** to bound ReAct loops, lock concurrent hold requests, and require librarian approval for inter-library loans or fee-bearing requests |
| **`observability` & `evaluation`** | `TraceCorrelationFilter` (`X-Trace-Id`), `ai_usage_records`, deterministic 10-category evaluation suite (`ai_evaluations`) | **Reuse + extend** with recommendation relevance, genre-blend accuracy, and zero-hallucinated-book evaluators |

---

## 2. Core Library AI Features

### F1. Multi-Genre & Descriptive Book Recommendation (Hybrid RAG + Reranking)
- **Natural-Language Discovery**: Supports blended and descriptive queries:
  - *"novel + history"* → Historical Fiction / Narrative History with strong storytelling
  - *"fiction + science"* → Hard Sci-Fi, Techno-thrillers, Speculative Fiction
  - *"short mystery set in winter, not too violent"* → Semantic tone match + page-count/content filters
  - *"something like Dune but faster paced"* → Similarity around themes + pacing rerank
- **Hybrid Scoring Formula** (never pure vector similarity alone):
  1. **Semantic Vector Similarity** (`1 - (embedding <=> query_vector)`) against rich book embeddings.
  2. **Facet / Genre Blend Match** (e.g., boost books matching *both* `Novel` and `History` tags over books matching only one).
  3. **Quality & Popularity Signal** (normalized rating / borrow popularity prior).
  4. **Availability & Freshness Boost** (optional boost when a copy is currently `AVAILABLE` at the reader's branch).
  5. **Diversity Reranking (MMR)** so top-5 results don't return 5 books from the same author or series.

### F2. Live Catalog, Branch Availability & Member Tools (`@Tool`)
- **Zero Hallucinated Books or Stock**: The LLM never invents ISBNs, call numbers, or copy counts from training weights.
- **Read-Only Tools**:
  - `semanticBookSearch(query, genres, excludeGenres, maxPages, minYear, format, topK)`
  - `getBookDetails(bookId)`
  - `checkCopyAvailability(bookIds, branchId)` *(live call to Library API)*
  - `getMemberReadingHistory(limit)` *(self-scoped via `TenantContext.userId()` so already-read books can be excluded or used as taste anchors)*
  - `getActiveLoansAndHolds()`
- **Mutating Tools (Verified + Idempotent)**:
  - `placeBookHold(bookId, branchId, pickupFormat)` → paired with `HoldWriteVerifier` (`GET /v1/holds/{id}`)
  - `renewLoan(loanId)` → paired with `LoanWriteVerifier` (`GET /v1/loans/{id}`)
  - `cancelBookHold(holdId)` → paired with `HoldCancelVerifier`

### F3. Library Policy & Research RAG
- Ingests library handbooks, borrowing limits, membership tiers, late-fee rules, digital lending instructions (Libby/OverDrive/EPUB), and curated reading-club guides into `ai_documents` / `ai_document_chunks`.
- Answers policy questions with inline citations `*(Borrowing Policy §2)*`.

### F4. Conversational Refinement & Reader Taste Memory
- **Short-Term Working Memory (`ai_conversations` / `ai_messages`)**: Supports follow-ups like *"#2 sounds too dark, give me 3 lighter alternatives"* or *"which of those are available as audiobooks?"*.
- **Long-Term Reader Preferences (`ai_memories`, `USER_PREFERENCE`)**: Remembers *"prefers audiobooks"*, *"loves historical fiction and science"*, *"exclude horror"* — while `MemoryPolicyValidator` strictly blocks storing mutable loan due dates, fines, or copy counts.

### F5. Guardrails, Security & Human-in-the-Loop
- **Scope Attenuation**: Recommendation / catalog Q&A intents only expose `READ_ONLY` tools. Placing a hold or renewing a loan requires explicit write intent or confirmation (`confirmScopeChange=true`).
- **Member Isolation (`TargetUserScoped`)**: Reader A can never view Reader B's borrowing history or place holds on Reader B's card; librarians/admins can act on behalf of a member when authorized.
- **HITL Approvals (`ai_approvals`)**: Optional librarian approval for paid Inter-Library Loan (ILL) requests, restricted archive requests, or bulk holds (`>= N` items).

---

## 3. Architecture & Runtime Flows

### 3.1 System Context Architecture

```mermaid
flowchart LR
    Reader["Reader / Librarian UI (Web / Mobile)"] -->|"HTTPS + JWT"| Agent["library-ai-agent (Spring Boot 4.1 + Spring AI 2.0)"]
    Reader -->|"Direct Catalog / Loan CRUD"| LibAPI["Library Core API (Books, Copies, Loans, Holds, Members)"]

    Agent -->|"Authorized REST Calls (User JWT)"| LibAPI
    Agent -->|"Catalog Sync / Embedding Batch"| LibAPI
    Agent -->|"SQL + pgvector (HNSW + GIN)"| AIDB[("AI PostgreSQL 17 + pgvector")]
    Agent -->|"Locks / Token Revocation / Cache"| Redis[("Redis 7.2")]
    Agent -->|"ModelRoutingService"| LLM["LLM & Embedding Providers (Gemini / OpenAI / Claude / Ollama)"]
```

### 3.2 Book Recommendation + Live Availability Flow

```mermaid
sequenceDiagram
    participant U as Reader
    participant A as AgentOrchestrator
    participant P as PreferenceExtractor
    participant V as BookVectorStore (pgvector)
    participant M as MemoryService
    participant T as Library Tools (REST API)
    participant LLM as ChatClient (Gemini/OpenAI/Claude)

    U->>A: "Recommend top books: novel + history, available at Central Branch"
    A->>A: Validate JWT -> LibraryContext (libraryId, memberId, branchId)
    A->>M: Load USER_PREFERENCE (favorite genres/format, disliked tropes)
    A->>P: Extract structured filters (genres=[Novel, History], branch=Central)
    A->>V: Embed query -> Hybrid pgvector + GIN genre search (top 20 candidates)
    V-->>A: Candidate books (bookId, title, author, genres, synopsis, similarity)
    A->>A: ContextBuilder wraps candidates in <untrusted_context> + prompt rules
    A->>LLM: Execute ReAct turn (READ_ONLY tools only)
    LLM->>T: getMemberReadingHistory(limit=20)
    T-->>LLM: Recently borrowed bookIds (to avoid duplicates)
    LLM->>T: checkCopyAvailability(candidateBookIds, branchId)
    T-->>LLM: Live copy counts, shelf call numbers, waitlist sizes
    LLM-->>A: Top 5 ranked recommendations + grounded reasons + bookIds
    A->>A: StructuredOutputValidator + EntityReferenceExtractor (clickable book cards)
    A-->>U: Streamed SSE answer + book cards (with "Place Hold" CTA)
```

### 3.3 Catalog Ingestion & Hybrid Book Indexing Flow

> **Key Rule**: Chunking uses deterministic text splitting (`ChunkingService`) and does **not** use an AI model. However, **book indexing embeddings** and **search-time query embeddings** **must** use the exact same `EmbeddingModel` and vector dimension (`768`).

```mermaid
flowchart TD
    A["Library Catalog Sync Job / Webhook (Book Created or Updated)"] --> B["Fetch Book Metadata + Synopsis + Tags from Library API"]
    B --> C["Build Canonical Book Document\nTitle | Subtitle | Authors | Genres | Subjects | Audience | Synopsis"]
    C --> D["Compute SHA-256 content_hash"]
    D --> E{"Hash unchanged & ACTIVE?"}
    E -- "Yes" --> F["Skip embedding (0 API cost)"]
    E -- "No" --> G["Short TX1: Upsert ai_book_index (status = PENDING)"]
    G --> H["EmbeddingService (OUTSIDE DB TX): Batch=8 -> 768-dim vector"]
    H -- "Success" --> I["Short TX2: Save embedding + GIN facets + status = ACTIVE"]
    H -- "Provider Error" --> J["Keep previous ACTIVE vector live or mark FAILED -> retry later"]
```

---

## 4. Data & Vector Schema Extensions

Keep the 13 `ai_*` operational tables from `crm-ai-agent` (`ai_model_configs`, `ai_conversations`, `ai_messages`, `ai_agent_runs`, `ai_agent_steps`, `ai_tool_executions`, `ai_documents`, `ai_document_chunks`, `ai_memories`, `ai_approvals`, `ai_usage_records`, `ai_audit_logs`, `ai_evaluations`), scoped by `library_id BIGINT NOT NULL` (replacing `company_id` if multi-library SaaS, or single-tenant `library_id = 1`).

Add **`ai_book_index`** for hybrid semantic + metadata book recommendations:

```sql
CREATE TABLE ai_book_index (
    id                UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    library_id        BIGINT NOT NULL,
    external_book_id  VARCHAR(128) NOT NULL,
    isbn13            VARCHAR(32),
    title             VARCHAR(500) NOT NULL,
    authors           TEXT[] NOT NULL DEFAULT '{}',
    genres            TEXT[] NOT NULL DEFAULT '{}',   -- e.g. {'Novel','Historical Fiction'}
    subjects          TEXT[] NOT NULL DEFAULT '{}',   -- e.g. {'World War II','Science','Biography'}
    formats           TEXT[] NOT NULL DEFAULT '{}',   -- e.g. {'PRINT','EBOOK','AUDIOBOOK'}
    language          VARCHAR(32) NOT NULL DEFAULT 'en',
    page_count        INTEGER,
    published_year    INTEGER,
    rating_avg        NUMERIC(3, 2),
    popularity_score  DOUBLE PRECISION NOT NULL DEFAULT 0.0,
    canonical_text    TEXT NOT NULL,                  -- text actually embedded
    content_hash      VARCHAR(64) NOT NULL,
    embedding         vector(768),
    status            VARCHAR(30) NOT NULL DEFAULT 'PENDING',
    updated_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_ai_book_index_library_book UNIQUE (library_id, external_book_id)
);

-- Fast cosine ANN search
CREATE INDEX idx_ai_book_index_embedding_hnsw
    ON ai_book_index USING hnsw (embedding vector_cosine_ops)
    WHERE status = 'ACTIVE';

-- Fast multi-genre / tag / format filtering (hybrid SQL + pgvector)
CREATE INDEX idx_ai_book_index_genres_gin ON ai_book_index USING gin (genres);
CREATE INDEX idx_ai_book_index_subjects_gin ON ai_book_index USING gin (subjects);
CREATE INDEX idx_ai_book_index_formats_gin ON ai_book_index USING gin (formats);
CREATE INDEX idx_ai_book_index_library_status ON ai_book_index (library_id, status);
```

### Hybrid Candidate Query Pattern (`BookVectorStore`)
For a blended query like *"novel + history"* (`queryGenres = ['Novel', 'History']`):
1. Filter `WHERE library_id = :libraryId AND status = 'ACTIVE'` (plus optional hard filters like `language`, `page_count <= :maxPages`, `formats && :formats`).
2. Compute:
   - `semantic_score = 1 - (embedding <=> CAST(:queryVec AS vector))`
   - `genre_overlap = cardinality(ARRAY(SELECT unnest(genres) INTERSECT SELECT unnest(:requestedGenres))) / GREATEST(cardinality(:requestedGenres), 1)::float`
   - `hybrid_score = 0.65 * semantic_score + 0.25 * genre_overlap + 0.10 * COALESCE(popularity_score, 0)`
3. Return top `20` candidates to Java for MMR diversity reranking and live availability checking via `@Tool`.

---

## 5. Phased Implementation Roadmap

| Phase | Milestone | Key Deliverables | Acceptance Criteria |
|---|---|---|---|
| **Phase 0** | **Foundation & Provider Setup** | Clone `crm-ai-agent` core (`provider`, `security`, `common`, `observability`, `reliability`, `audit`); rename domain context `companyId` → `libraryId`; configure Gemini/OpenAI/Claude/Ollama via `BronxAiProviderProperties` (`LibraryAiProviderProperties`); disable OTLP exporters by default (`management.opentelemetry.enabled`, `management.logging.export.otlp.enabled`, `management.tracing.export.otlp.enabled`). | App boots cleanly with Flyway V1, `/actuator/health` is `UP`, `mvn test` baseline passes. |
| **Phase 1** | **Book Catalog Hybrid Index (`ai_book_index`)** | Flyway V2 for `ai_book_index` (`vector(768)` HNSW + GIN arrays); `BookCatalogSyncService` (split `TX1`/`Embed`/`TX2`, SHA-256 skip); `BookQueryParser` (extract genres, exclusions, length, format); `BookVectorStore` + `HybridRecommendationService` (hybrid scoring + MMR diversity). | Querying *"novel + history"* or *"fiction + science"* returns relevant, diverse top-K books from `pgvector` with `< 150ms` DB query latency. |
| **Phase 2** | **Library Policy & Guide RAG** | Reuse `rag` (`ai_documents` / `ai_document_chunks`) and `context` (`ContextValidator`, `ContextCompressor`) for library rules, borrowing limits, e-book setup guides, and reading lists. | Policy queries return cited snippets (`*(Policy §N)*`); prompt-injection payloads inside docs are neutralized. |
| **Phase 3** | **Library `@Tool`s & Recommendation Agent** | Replace CRM tools with `LibraryCatalogTools`, `AvailabilityTools`, `MemberHistoryTools`; extend `IntentClassifier` (`BOOK_RECOMMENDATION`, `CATALOG_LOOKUP`, `POLICY_QA`, `HOLD_MUTATION`); configure `AllowedToolPolicy`; add `EntityReferenceExtractor` for clickable `BOOK` cards + SSE streaming (`/api/v1/agent/runs/stream`). | Agent calls live `checkCopyAvailability` and `getMemberReadingHistory`, never fabricates unavailable copies or fake ISBNs, streams progressive updates. |
| **Phase 4** | **Reader Personalization & Multi-Turn Memory** | Wire `ai_conversations` + `ai_memories` (`USER_PREFERENCE` for favorite genres/authors/formats, `CONVERSATION_SUMMARY`); update `MemoryPolicyValidator` to block mutable loan/availability caching; support follow-ups (*"lighter tone"*, *"only audiobooks"*). | Follow-up turns refine recommendations consistently without losing prior constraints or leaking Member A preferences to Member B. |
| **Phase 5** | **Verified Holds, Renewals & HITL Approvals** | Add write tools (`placeBookHold`, `renewLoan`, `cancelBookHold`) with `Idempotency-Key`, Redis resource locks, paired `WriteToolVerifier`s (read-after-write `GET`), and `ai_approvals` gate for paid ILL or bulk holds. | Hold placement never reports `COMPLETED` unless verified via `GET /v1/holds/{id}`; duplicate clicks replay safely (`409` on mismatch). |
| **Phase 6** | **Recommendation Eval Suite & Tuning** | Add `RecommendationEvaluator` cases to `evaluation` module: blended-genre precision@5 (*"novel+history"*, *"fiction+science"*), already-read exclusion accuracy, availability truthfulness, cross-member isolation, and loop/cost budgets. | Automated eval suite meets pass threshold (`>= 0.85`) before every prompt or reranking weight change. |

---

## 6. Critical Engineering Guardrails (Lessons from `crm-ai-agent`)

1. **Same Embedding Model & Dimension for Index and Search**:
   - `ChunkingService` does not use an AI model, and `ChatModel` can differ from `EmbeddingModel` — **but** indexing (`ai_book_index` / `ai_document_chunks`) and query search (`DocumentRetrievalService` / `BookVectorStore`) **must** use the exact same embedding model (e.g., `gemini-embedding-001` at `768` dims). Switching models requires re-embedding active records.
2. **Never Hold DB Transactions Across LLM/Embedding HTTP Calls**:
   - Always split `TX1 (PENDING)` → release DB connection → `EmbeddingModel` HTTP call → `TX2 (ACTIVE)`.
3. **Never Trust LLM-Generated IDs or Stock**:
   - Validate all `bookId` / `branchId` / `holdId` tool arguments, derive `memberId` / `libraryId` strictly from verified JWT claims, and run read-after-write verification before confirming any hold or loan renewal.
4. **Never Cache Live Copy Availability in `ai_memories`**:
   - Store enduring reader tastes in `ai_memories`, and always fetch branch copy availability and loan status live via `@Tool`.
5. **Spring AI `2.0.3` + Spring Boot `4.1.3` Runtime Gotchas Already Solved**:
   - Pass **both** sync and async clients (`openAiClientAsync` / `anthropicClientAsync`) when constructing `OpenAiChatModel` / `AnthropicChatModel` programmatically so Spring AI does not fall back to OS env vars (`OPENAI_API_KEY` / `ANTHROPIC_API_KEY`).
   - Attach an OkHttp response normalizer on OpenAI-compatible `/embeddings` calls (like Gemini `/v1beta/openai/embeddings`) to supply default `usage` when omitted.
   - Disable Spring Boot `4.1.3` OTLP exporters explicitly via `management.opentelemetry.enabled`, `management.tracing.export.otlp.enabled`, `management.logging.export.otlp.enabled`, and `management.otlp.metrics.export.enabled` when no local OTel collector is running.
