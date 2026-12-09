---
trigger: glob
globs: "**/*.java, pom.xml, src/main/resources/application*.yml"
description: "Java 25 and Spring Boot 4 modular monolith coding standards for crm-ai-agent."
---

# Java & Spring Boot Rules (`crm-ai-agent`)

## Language & Framework Standards
- Use **Java 25** features idiomatically (`record`s for DTOs/value objects, sealed interfaces for state/result envelopes, pattern matching, `Instant` in UTC).
- Use **Spring Boot 4.1.x** modular starters (`spring-boot-starter-webmvc`, `spring-boot-starter-flyway`, `spring-boot-starter-opentelemetry`).
- **Forbidden without explicit ADR**: Lombok, MapStruct, LangChain4j, Kotlin, or secondary ORM/persistence frameworks.

## Architecture & SOLID
- Enforce modular monolith package boundaries under `com.bronx.ai.<module>`.
- Use **constructor injection exclusively** (no `@Autowired` field injection).
- Keep controllers thin: validate request DTOs (`@Valid`), delegate to a single cohesive application service, return response DTOs.
- Never expose JPA entities directly in controller signatures or serialize them in API responses.
- Avoid unnecessary single-implementation interfaces unless polymorphism, provider abstraction, or test boundaries require them.
- Keep service classes cohesive; split giant services by domain responsibility.

## Repositories & Transactions
- Repositories perform persistence only; no business orchestration or external HTTP calls inside repositories.
- Declare `@Transactional` at service boundaries intentionally; use `@Transactional(readOnly = true)` for queries.
- Never hold a database transaction open across slow LLM or external CRM HTTP calls.

## Exception Handling, Logging & Configuration
- Centralize HTTP error translation via `@RestControllerAdvice` returning RFC 7807 `ProblemDetail` or typed error envelopes without leaking stack traces or internal SQL.
- Use SLF4J structured key-value logging (`log.atInfo().addKeyValue(...)` or consistent MDC correlation keys `traceId`, `runId`, `conversationId`, `companyId`). Never log tokens, API keys, passwords, or customer PII.
- Bind external settings with immutable `@ConfigurationProperties` Java `record`s validated with Bean Validation (`@Validated`). Never hardcode secrets or environment URLs.
