---
trigger: model_decision
description: "Apply when designing or implementing Spring AI integrations, prompts, LLM provider routing, tool calling, RAG pipelines, memory, agent orchestration, structured output, or AI evaluations."
---

# AI Engineering Rules (`crm-ai-agent`)

## Spring AI & Provider Abstraction
- Use official **Spring AI 2.0.x** APIs (`ChatClient`, `ChatModel`, `EmbeddingModel`, Advisors, Tool Calling, Structured Output). Never invent framework APIs or mix in LangChain4j.
- Route all LLM calls through `com.bronx.ai.provider` (`ModelRoutingService` + `BronxAiProviderProperties` + `ai_model_configs`). Never hardcode model names or provider-specific classes inside domain/agent services.
- Support Ollama (Ollama Cloud with Bearer API key & local Ollama) first, keeping the contract clean for OpenAI, Google Gemini, and Anthropic Claude.

## Prompt Management & Context Engineering
- Externalize prompt templates under `src/main/resources/prompts/` (versioned and testable); do not scatter long prompt strings across Java code.
- Construct prompts exclusively through `ContextBuilder` enforcing `ContextPolicy`, token budgets, and `ContextValidator`.
- Wrap all RAG chunks, user notes, and CRM free-text fields in explicit untrusted-data delimiters so retrieved text cannot become authoritative instructions.

## Tool Calling & Verification
- Every tool must return a strongly typed response envelope (`SUCCESS`, `ERROR`, `RETRYABLE_ERROR`, `UNAUTHORIZED`).
- Tools call authorized Bronx CRM REST APIs only; never expose SQL execution tools.
- Never fabricate tool results when a tool fails or times out.
- Every state-changing CRM write tool must pass through `VerificationService` (read-after-write verification) before the agent reports success.

## RAG, Memory & Agent Execution
- Enforce `WHERE company_id = :tenantId` on every `pgvector` similarity search and return traceable source citations (`documentId`, `chunkIndex`, `title`).
- Memory (`ai_memories`) stores preferences and summaries only—never authoritative prices, balances, invoices, or inventory counts. Apply TTL expiration and tenant isolation strictly.
- Bound every agent run with explicit max iterations, max tool calls, latency timeout, token budget, retry budget, and duplicate-call detection.
- Validate structured outputs against typed Java `record` schemas before acting on model decisions.
- Measure prompt, retrieval, and agent changes against repeatable evaluation datasets (`ai_evaluations`).
