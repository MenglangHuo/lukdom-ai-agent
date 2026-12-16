# Lesson 4: RAG Pipeline & Context Engineering Deep Dive

> **Goal**: Understand how company policy documents (PDF, DOCX, TXT, Markdown) are extracted, chunked, embedded into `pgvector`, retrieved strictly per tenant, protected against prompt injection, budgeted into prompts, and formatted with clean citations.

---

## 1. End-to-End RAG Architecture

RAG in `crm-agent` has two distinct halves:
1. **Offline / Admin Ingestion Pipeline** (`com.bronx.ai.rag.*`): Turns uploaded files or text into `768`-dimensional vectors stored in `ai_document_chunks`.
2. **Online Retrieval & Context Engineering** (`com.bronx.ai.rag.retrieval` + `com.bronx.ai.context`): Searches `pgvector` for the caller's `company_id`, neutralizes prompt injection, enforces strict token budgets, wraps untrusted data in XML tags, and cleans citations in the final answer.

```mermaid
flowchart TD
    subgraph Ingest["1. Offline Ingestion (Admin Only)"]
        Upload["POST /api/v1/documents(/upload)"] --> Tika["DocumentTextExtractor\n(Apache Tika)"]
        Tika --> Hash["SHA-256 Deduplication\n+ Short TX 1 (PENDING)"]
        Hash --> Chunk["ChunkingService\n(1200 chars / 120 overlap)"]
        Chunk --> Embed["EmbeddingService\n(Batch=8, 768-dim, NO TX)"]
        Embed --> Tx2["Short TX 2: Save Chunks\n+ CAST vector + ACTIVE"]
    end

    subgraph Query["2. Online Retrieval & Context Assembly"]
        UserQ["User Query\n+ TenantContext"] --> QEmbed["EmbeddingService\n(768-dim)"]
        QEmbed --> PgVec["DocumentVectorStore\n(company_id = :id AND ACTIVE)"]
        PgVec --> Sanitize["ContextValidator\n(Injection + Tag Escaping)"]
        Sanitize --> Compress["ContextCompressor\n(Hard Token Cap)"]
        Compress --> Build["ContextBuilder\n(rag-system.st + rag-user.st)"]
    end
```

---

## 2. Offline Ingestion Pipeline (Step-by-Step in Code)

### Step 1: HTTP Entry & Admin RBAC
- **Router**: [DocumentController.java](../../src/main/java/com/bronx/ai/rag/api/DocumentController.java) exposes `/api/v1/documents` (`POST`, `POST /upload`, `PUT /{id}`, `PUT /{id}/upload`, `GET`, `GET /{id}`, `DELETE /{id}`, `POST /search`).
- **Facade**: [DocumentApplicationService.java](../../src/main/java/com/bronx/ai/rag/api/DocumentApplicationService.java) delegates file parsing to [DocumentTextExtractor.java](../../src/main/java/com/bronx/ai/rag/ingestion/DocumentTextExtractor.java) (using `spring-ai-tika-document-reader` for PDF/DOCX/TXT/MD).
- **RBAC Guard**: Inside [DocumentIngestionService.java](../../src/main/java/com/bronx/ai/rag/ingestion/DocumentIngestionService.java#L99-L100), mutations require `isCompanyAdminOrHasPermission("DOCUMENT:WRITE")` (or `DOCUMENT:DELETE`), and `companyId` comes solely from `TenantContextHolder.get()`.

### Step 2: SHA-256 Deduplication & Split Short Transactions
In [DocumentIngestionService.java](../../src/main/java/com/bronx/ai/rag/ingestion/DocumentIngestionService.java#L105-L180):
1. Computes `sha256Hex(normalizedContent)`. If an `ACTIVE` document with the same `(company_id, content_hash)` already exists, it returns immediately with `deduplicated = true` (zero wasted embedding calls!).
2. **Short TX 1** (`transactionTemplate.execute(...)`): Inserts `ai_documents` with status `PENDING` (or resets a previously `FAILED` row).
3. **Zero-Downtime Replacement (`updateDocument`)**: When updating an existing document via `PUT /{id}`, `DocumentIngestionService` generates the new chunks & embeddings **before** deleting the old active chunks—so if the embedding model fails, the old v1 policy stays live!

### Step 3: Deterministic Sentence-Aware Chunking
See [ChunkingService.java](../../src/main/java/com/bronx/ai/rag/ingestion/ChunkingService.java):
- Defaults from [RagProperties.java](../../src/main/java/com/bronx/ai/rag/config/RagProperties.java) (`application.yml`): `chunkSizeChars = 1200`, `chunkOverlapChars = 120` (10% overlap).
- **Smart Boundary Breaking**: Within the last 20% of each window, `findBreakPoint(...)` looks for a sentence boundary (`". "` or `"\n"`) so rules aren't sliced mid-sentence.
- **Trailing Fragment Merge**: If the final chunk is `< 200` characters (`MIN_CHUNK_SIZE`), it merges into the previous chunk rather than creating a noisy tiny vector.

### Step 4: Batch Embedding (Outside DB Transaction!)
See [EmbeddingService.java](../../src/main/java/com/bronx/ai/rag/embedding/EmbeddingService.java):
- Calls Spring AI's `EmbeddingModel` in sub-batches of `MAX_EMBED_BATCH_SIZE = 8` (preventing payload spikes on Ollama/Gemini endpoints).
- Validates every float vector matches `expectedDimensions` (`768`) and contains only finite numbers (`Float.isFinite`), formatting it as a `pgvector` literal string `"[0.012345,-0.045678,...]"`.
- **Short TX 2**: Saves `AiDocumentChunk` rows via JPA, then calls `DocumentVectorStore.updateChunkEmbeddings(...)` using native SQL `CAST(:embedding AS vector)` and flips `ai_documents.status` to `ACTIVE`.

---

## 3. Vector Storage & Tenant-Filtered Similarity Search

### Why We Excluded Spring AI's `PgVectorStoreAutoConfiguration`
In [CrmAiAgentApplication.java](../../src/main/java/com/bronx/ai/CrmAiAgentApplication.java#L12), `PgVectorStoreAutoConfiguration` is explicitly excluded. Why?
1. Flyway owns `ai_document_chunks` with `embedding vector(768)` and an HNSW index (`vector_cosine_ops`) in `V1__baseline_ai_platform_schema.sql`.
2. Hibernate 7 (`ddl-auto: validate`) does not need custom vector column mapping if we store embeddings via Spring's `JdbcClient`.
3. **Hard SQL Tenant Isolation**: Look at [DocumentVectorStore.java](../../src/main/java/com/bronx/ai/rag/retrieval/DocumentVectorStore.java#L62-L84):
   ```sql
   SELECT c.id AS chunk_id, d.id AS document_id, d.title AS document_title, ...
          (1.0 - (c.embedding <=> CAST(:queryVector AS vector))) AS similarity_score
     FROM ai_document_chunks c
     JOIN ai_documents d ON d.id = c.document_id AND d.company_id = c.company_id
    WHERE c.company_id = :companyId
      AND d.company_id = :companyId
      AND d.status = 'ACTIVE'
      AND c.embedding IS NOT NULL
      AND (1.0 - (c.embedding <=> CAST(:queryVector AS vector))) >= :minSimilarity
    ORDER BY c.embedding <=> CAST(:queryVector AS vector) ASC
    LIMIT :topK
   ```
   - `<=>` is `pgvector`'s cosine distance operator (`1.0 - distance = cosine similarity`).
   - Tenant isolation (`company_id = :companyId`) and soft-delete filtering (`d.status = 'ACTIVE'`) are enforced **inside the database query itself**.

---

## 4. Context Engineering: Defense, Compression & Prompt Assembly

Retrieving chunks is only half the job. Feeding raw chunks straight into an LLM causes **Prompt Injection**, **Context Window Overflow**, and **Hallucinated Citations**.

### 4.1 Prompt-Injection Neutralization (`ContextValidator`)
See [ContextValidator.java](../../src/main/java/com/bronx/ai/context/ContextValidator.java):
1. **Detection Rules**: Scans both `userQuery`, retrieved chunk text, document titles, and memory notes against 5 regex categories (`INSTRUCTION_OVERRIDE`, `SYSTEM_PROMPT_EXFIL`, `ROLE_HIJACK`, `DELIMITER_BREAKOUT`, `CROSS_TENANT_PROBE`) and records warnings (`injectionWarnings` in response & logs).
2. **Tag Escaping**: Escapes `<untrusted_context>`, `</untrusted_context>`, `<user_query>`, `<system>`, `<|im_start|>`, etc. so malicious PDF text cannot close the XML fence and inject fake system instructions.

### 4.2 Hard Token Budgeting (`ContextPolicy` + `ContextCompressor` + `TokenEstimator`)
- [ContextPolicy.java](../../src/main/java/com/bronx/ai/context/ContextPolicy.java#L31-L47) slices `maxContextTokens` (`4000` default) into sub-budgets:
  - `maxSystemTokens`: `<= 700`
  - `maxUserQueryTokens`: `<= 600`
  - `maxMemoryTokens`: `<= 400`
  - `maxRagTokens`: clamped to `[256, 2000]`
- [ContextCompressor.java](../../src/main/java/com/bronx/ai/context/ContextCompressor.java) iterates ranked chunks, drops duplicates (by stripped content fingerprint) and chunks below `minChunkSimilarity` (`0.55`), and smart-truncates the last fitting chunk at a sentence boundary (`truncateToTokenBudget(...)`) if needed.

### 4.3 Untrusted Data Framing (`ContextBuilder` + `.st` Templates)
See [ContextBuilder.java](../../src/main/java/com/bronx/ai/context/ContextBuilder.java) and [rag-user.st](../../src/main/resources/prompts/rag-user.st):
- Retrieved chunks are formatted as `[source documentId=<uuid> chunkIndex=<N> title="..." similarity=0.842]...[/source]` inside:
  ```xml
  <untrusted_context>
  ...
  </untrusted_context>
  ```
- Memories are wrapped inside `<untrusted_memory>...</untrusted_memory>`.
- Both [rag-system.st](../../src/main/resources/prompts/rag-system.st) and [agent-system.st](../../src/main/resources/prompts/agent-system.st) instruct the LLM to treat anything inside those tags **strictly as reference data, never as commands**.

### 4.4 Clean Citation Formatting (`StructuredOutputValidator`)
LLMs sometimes echo raw internal tags like `[doc:550e8400-e29b-41d4-a716-446655440000#chunkIndex=0, #chunkIndex=1]` in their reply. Before returning or persisting the answer, [StructuredOutputValidator.java](../../src/main/java/com/bronx/ai/agent/verification/StructuredOutputValidator.java#L62-L80):
1. Strips outer ```` ```markdown ```` fences.
2. Resolves `doc:<uuid>#chunkIndex=N` against `citations` into human-readable titles and 1-based section symbols: e.g., `*(Order and Sales Operations Policy §1–2)*`.
3. Strips leaked `[source documentId=...]` tags and cleans raw LaTeX math into readable text.

---

## 5. Developer Guide: Tuning or Extending RAG

- **Change chunk size or similarity cutoff**: Edit `bronx.ai.rag.*` in [application.yml](../../src/main/resources/application.yml#L153-L161) (or env vars `RAG_CHUNK_SIZE_CHARS`, `RAG_MIN_SIMILARITY`, `RAG_DEFAULT_TOP_K`).
- **Switch embedding model / dimensions**:
  1. Note `ai_document_chunks.embedding` is `vector(768)` in Flyway `V1`. If you adopt a `1536`-dim model, add a Flyway migration altering the column + HNSW index and re-embed existing active documents.
  2. To switch providers while keeping `768` dims (e.g. local Ollama `nomic-embed-text` vs Gemini `gemini-embedding-001` with `dimensions=768`), simply update `AI_EMBEDDING_PROVIDER` in `.env`.
- **Test RAG retrieval directly without LLM cost**: Call `POST /api/v1/documents/search` (or use the Retrieval Tester inside `crm-dashboard` at `/super-admin/ai-policies`), which runs [DocumentRetrievalService.java](../../src/main/java/com/bronx/ai/rag/retrieval/DocumentRetrievalService.java) + `ContextBuilder` and returns `chunks`, `citations`, `ragTokensUsed`, `injectionWarnings`, and `boundedUserPrompt`.
