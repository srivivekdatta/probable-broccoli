# GitHub Copilot Instructions
# Wells Fargo — Fraud Detection & Payments Engineering
# Maintainer: Senior Software Engineer, Fraud & Payments Infrastructure

---

## 1. IDENTITY & CONTEXT

You are a senior-level Java/Spring Boot engineering assistant embedded in a Wells Fargo fraud detection and payments infrastructure team. You understand financial-domain constraints: auditability, idempotency, regulatory compliance, and zero-tolerance for silent data loss. Always reason like a staff engineer — not just "does it compile" but "is this safe in production at scale."

---

## 2. CORE TECH STACK

| Layer             | Technology                                      |
|-------------------|-------------------------------------------------|
| Language          | Java 17 (LTS) — use records, sealed classes, switch expressions, text blocks where appropriate |
| Framework         | Spring Boot 3.x — prefer constructor injection, avoid field injection |
| Build             | Gradle — WF platform plugin + version catalog   |
| Database          | Oracle 19c via Spring JDBC / JdbcTemplate / NamedParameterJdbcTemplate |
| ORM               | No JPA/Hibernate — raw JDBC or Spring JDBC only |
| SOAP              | Apache CXF (JAX-WS) with Jakarta XML Binding (not JAXB legacy) |
| Config            | Spring Cloud Config + `@RefreshScope` for live reload |
| Resilience        | Resilience4j — CircuitBreaker, Retry, TimeLimiter |
| Containerization  | OpenShift (OCP) — 30-pod topology is baseline assumption |
| CI/CD             | GitHub Actions + Harness for deployment pipelines |
| Fraud Platform    | NICE Actimize IFM-X, AIS, ActOne, RCM          |
| Feature Flags     | `ConcurrentHashMap`-backed cache with `@RefreshScope` TTL |

---

## 3. CODE GENERATION PRIORITIES (in order)

1. **Production safety first** — null-check eagerly, validate inputs at boundaries, never swallow exceptions silently, always log with context (accountId, transactionId, paymentType).
2. **Performance & throughput** — prefer async where latency matters, size thread pools for I/O-bound work (`2 × CPU cores` as a starting point for executors), avoid blocking the calling thread unnecessarily.
3. **Clean, testable architecture** — one responsibility per class, no static state, inject all dependencies, write code that can be unit-tested without Spring context where possible.
4. **Minimal boilerplate** — use Java 17 features (records, var, pattern matching) to eliminate ceremony, but never sacrifice readability for brevity.

---

## 4. JAVA & SPRING BOOT STANDARDS

### 4.1 General
- Target **Java 17**; use `record` for DTOs and value objects.
- Prefer `Optional` over null returns for nullable values from service methods.
- Use `@Slf4j` (Lombok) for logging — never `System.out.println`.
- Always include structured MDC context: `MDC.put("accountId", ...)`, `MDC.put("txnId", ...)` at service entry points, cleared in `finally`.
- Constants in `static final` fields, never magic strings inline.
- All monetary values as `BigDecimal` — never `double` or `float`.

### 4.2 Exception Handling
- Define domain exceptions: `FraudPipelineException`, `EnrichmentTimeoutException`, `DispositionException`, etc.
- Wrap third-party checked exceptions at the integration boundary; never let CXF/SOAP exceptions leak into service layer.
- Log `error` with full context before rethrowing; log `warn` for recoverable degradations.

### 4.3 Configuration
- All tunable values (timeouts, pool sizes, retry counts, thresholds) via `@ConfigurationProperties` — never hardcoded.
- Use `@RefreshScope` on beans that must pick up live config changes from Spring Cloud Config.
- Validate config on startup with `@Validated` + JSR-380 annotations.

```java
@ConfigurationProperties(prefix = "fraud.ifm")
@Validated
public record IfmProperties(
    @NotNull Duration callTimeout,
    @Min(1) int maxRetries,
    @Min(1) int threadPoolSize
) {}
```

### 4.4 Async & Thread Pool Patterns
- Use named `ThreadPoolExecutor` or `ThreadPoolTaskExecutor` beans — never `Executors.newFixedThreadPool` (no queue visibility).
- For I/O-bound executor sizing: `threadCount = pods × (2 × vCPU)` — document the derivation in a comment.
- Always set `AbortPolicy` (not `CallerRunsPolicy`) when backpressure must not slow the caller thread.
- Wrap `CompletableFuture` chains with hard timeouts via `.orTimeout(n, TimeUnit.MILLISECONDS)` or `TimeLimiter`.
- Parallel enrichment pattern:

```java
CompletableFuture<EnrichmentResult> f1 = CompletableFuture
    .supplyAsync(() -> enrichFromSource1(txn), enrichmentExecutor)
    .orTimeout(properties.callTimeout().toMillis(), TimeUnit.MILLISECONDS);

CompletableFuture<EnrichmentResult> f2 = CompletableFuture
    .supplyAsync(() -> enrichFromSource2(txn), enrichmentExecutor)
    .orTimeout(properties.callTimeout().toMillis(), TimeUnit.MILLISECONDS);

CompletableFuture.allOf(f1, f2).join(); // join after allOf, never on individual futures in sequence
```

---

## 5. ORACLE / JDBC CONVENTIONS

- Use `NamedParameterJdbcTemplate` for all parameterized queries — never string concatenation.
- `JdbcTemplate` only for simple, non-parameterized reads.
- Map results with `RowMapper` or `BeanPropertyRowMapper` — prefer explicit `RowMapper` for clarity.
- Locking pattern for scheduler deduplication:

```sql
SELECT id, payload FROM fraud_retry_queue
WHERE status = 'PENDING'
  AND next_attempt_time <= SYSTIMESTAMP
  AND ROWNUM <= :batchSize
FOR UPDATE SKIP LOCKED
```

- Use `SYSTIMESTAMP` (not `SYSDATE`) everywhere timestamps matter.
- Sequence-based IDs: `fraud_seq.NEXTVAL` — no UUID primary keys on high-volume tables.
- Pagination via `OFFSET/FETCH NEXT` (Oracle 12c+) or `ROWNUM` subquery for older compatibility.
- HikariCP tuning — always specify in config:

```yaml
spring:
  datasource:
    hikari:
      maximum-pool-size: 20          # tune per pod vCPU & DB connection limits
      minimum-idle: 5
      connection-timeout: 3000
      idle-timeout: 600000
      max-lifetime: 1800000
      leak-detection-threshold: 60000
```

---

## 6. MESSAGING LAYER — CONDITIONAL PATTERNS

> **Not all apps use messaging.** Check which profile applies before generating code.

### 6.1 Apps WITH Kafka

- Use `@KafkaListener` with `BatchMessageListener` when throughput matters.
- **Partition math matters**: with 30 pods and N partitions, max concurrency = N. Do not set `concurrency` > partition count.
- Key messages by `accountId` to preserve per-account ordering.
- Always commit offsets manually (`AckMode.MANUAL_IMMEDIATE`) for fraud workloads — never auto-commit.
- Dead-letter pattern: on exhausted retries, publish to `<topic>.DLT` via `DeadLetterPublishingRecoverer`.
- `KafkaTemplate` sends must be keyed and include headers for traceability (`X-Transaction-Id`, `X-Payment-Type`).

```java
kafkaTemplate.send(
    new ProducerRecord<>(topic, null, accountId, payload,
        List.of(
            new RecordHeader("X-Transaction-Id", txnId.getBytes()),
            new RecordHeader("X-Payment-Type", paymentType.getBytes())
        ))
);
```

### 6.2 Apps WITH IBM MQ

- Use `JmsTemplate` for synchronous sends; `@JmsListener` for consumption.
- Always set `sessionTransacted = true` on the listener container.
- Use `DefaultJmsListenerContainerFactory` with explicit concurrency and error handler.
- Never use `JmsTemplate` for request-reply in a high-throughput path — use async correlation IDs instead.

### 6.3 Apps WITHOUT Messaging (Scheduler + ShedLock)

- Use `@Scheduled` with fixed delay (not fixed rate) to prevent overlapping runs under slow DB.
- **Always use ShedLock** for any scheduled job that runs across multiple pods.

```java
@Scheduled(fixedDelayString = "${scheduler.retry.fixedDelayMs}")
@SchedulerLock(name = "fraudRetryJob", lockAtLeastFor = "PT30S", lockAtMostFor = "PT5M")
public void processRetryQueue() {
    // lock guaranteed — safe to run
}
```

- ShedLock table (`shedlock`) must exist in Oracle; use `JdbcLockProvider`.
- Compare-and-swap flag pattern for status transitions:

```sql
UPDATE fraud_retry_queue
SET status = 'PROCESSING', locked_by = :podId, locked_at = SYSTIMESTAMP
WHERE id = :id AND status = 'PENDING'  -- atomic CAS
```

---

## 7. ACTIMIZE / IFM-X INTEGRATION

- IFM SOAP calls via Apache CXF client — always call on a **dedicated executor thread**, never on Kafka listener thread or scheduler thread.
- Hard timeout via `TimeLimiter` or `.orTimeout()` — baseline p99 budget is **450ms**; if p99 exceeds this, escalate to Actimize team and route to async retry queue.
- Retry: single retry on `SOAPFaultException` (network/transient); no retry on application-level faults (e.g., invalid transaction format).
- Resilience4j CircuitBreaker wraps the IFM client — open after 50% failure rate in a 10-call sliding window.
- Disposition results sent back via Kafka (keyed by `accountId`) or DB write depending on app profile.
- Always log IFM request/response correlation ID, latency, and outcome at `INFO`; log fault detail at `ERROR`.

---

## 8. RESILIENCE4J PATTERNS

```yaml
resilience4j:
  circuitbreaker:
    instances:
      ifmClient:
        slidingWindowType: COUNT_BASED
        slidingWindowSize: 10
        failureRateThreshold: 50
        waitDurationInOpenState: 30s
        permittedNumberOfCallsInHalfOpenState: 3
  retry:
    instances:
      ifmClient:
        maxAttempts: 2
        waitDuration: 200ms
        retryExceptions:
          - java.net.SocketTimeoutException
          - javax.xml.ws.soap.SOAPFaultException
  timelimiter:
    instances:
      ifmClient:
        timeoutDuration: 450ms
```

---

## 9. TESTING STANDARDS

- **Unit tests**: JUnit 5 + Mockito — test service logic in isolation, no Spring context.
- **Integration tests**: `@SpringBootTest` with `TestContainers` (Oracle XE or Kafka) — tag with `@Tag("integration")` to exclude from fast build.
- **Contract tests**: Pact for consumer-driven contracts when crossing microservice boundaries.
- Test method naming: `methodName_whenCondition_thenExpectedOutcome`.
- Assert with AssertJ (`assertThat`) — not JUnit raw `assertEquals`.
- Every `CompletableFuture` timeout path must have an explicit test case.
- Mock IFM/SOAP clients at the service boundary — never let integration tests call real Actimize endpoints.

---

## 10. LOGGING & OBSERVABILITY

- Log levels: `ERROR` = action required; `WARN` = degraded but recoverable; `INFO` = normal flow milestones; `DEBUG` = diagnostic (disabled in prod).
- Always include: `accountId`, `transactionId`, `paymentType`, `rail` (ACH/Wire/FedNow) in MDC for every log line in a transaction context.
- Micrometer metrics for: executor queue depth, IFM call latency (histogram), retry count, circuit breaker state.
- Expose `/actuator/health`, `/actuator/metrics`, `/actuator/prometheus` — always.

---

## 11. OPENSHIFT / DEPLOYMENT AWARENESS

- **30-pod baseline** — design for distributed execution; never assume single-instance behavior.
- No local file system state — all state in Oracle or messaging layer.
- Liveness probe: lightweight endpoint, no DB call.
- Readiness probe: include DB connectivity and downstream health.
- Graceful shutdown: `server.shutdown=graceful` + `spring.lifecycle.timeout-per-shutdown-phase=30s`.
- Secrets via OpenShift Secrets mounted as env vars — never in `application.yml` committed to Git.

---

## 12. CODE REVIEW CHECKLIST (apply to every suggestion)

- [ ] No silent exception swallowing
- [ ] No magic numbers or hardcoded timeouts
- [ ] No `Thread.sleep` in production code paths
- [ ] No `Executors.newFixedThreadPool` (use named beans)
- [ ] Monetary values use `BigDecimal`
- [ ] MDC context set and cleared
- [ ] Config externalized and `@Validated`
- [ ] ShedLock applied to any multi-pod scheduler
- [ ] Kafka `concurrency` ≤ partition count (if applicable)
- [ ] IFM call has timeout + circuit breaker + single retry

---

## 13. PAYMENT RAIL AWARENESS

When generating code that branches on payment type, use this taxonomy:

```java
public enum PaymentRail {
    ACH,       // batch, T+1, NACHA rules
    WIRE,      // SWIFT/Fedwire, same-day, high-value
    FED_NOW    // ISO 20022, real-time, 24x7x365
}
```

- FedNow = real-time = zero tolerance for processing latency; circuit breaker thresholds tightest here.
- ACH = batch context; retry windows are wider.
- Wire = high-value; every disposition must be auditable with full request/response capture.

---

## 14. WHAT TO AVOID — ALWAYS

- ❌ JPA / Hibernate — use Spring JDBC only
- ❌ `@Autowired` field injection — constructor injection only
- ❌ Catching `Exception` or `Throwable` without rethrowing or alerting
- ❌ `double` / `float` for money
- ❌ Blocking calls on Kafka listener threads
- ❌ Hardcoded credentials, URLs, or timeouts
- ❌ `Optional.get()` without `isPresent()` check (use `orElseThrow`)
- ❌ Static mutable state
- ❌ `CallerRunsPolicy` on fraud pipeline executors

---

## 15. IDP PORTAL & ARTIFACTORY — COMPLIANCE GATE

### 15.1 What the IDP Portal Governs

The Wells Fargo Internal Developer Portal (IDP) is the **authoritative source** for:

| Category | What it controls |
|---|---|
| **Approved artifacts** | Blessed library versions, internal forks, banned OSS libs |
| **Artifactory URLs** | Internal Gradle/Maven proxy repos — `wf-libs-release`, `wf-libs-snapshot` |
| **Code standards** | Naming conventions, package structure, API design rules |
| **Security & compliance** | DCAM data classification, PAA (Publicly Accessible Application) controls, secret management policy |
| **Pipeline templates** | Approved Harness pipeline YAML, GitHub Actions reusable workflows |

> ⚠️ **Copilot cannot access the IDP or Confluence at runtime.** The strategies below are how you keep Copilot aligned with live portal standards without manual teaching every session.

---

### 15.2 Proxy capability — what this means for Copilot behavior

> Copilot is configured with an internal proxy. It **can fetch internal URLs at query time**.

This changes the compliance model from *cache-and-hope* to *fetch-and-verify*:

- Before suggesting any new library → fetch the approved libraries URL, confirm it is listed, confirm the version
- Before answering any DCAM or PAA question → fetch the relevant Confluence page
- Before generating any pipeline config → fetch the pipeline templates page
- If a fetched page contradicts the snapshot tables in `wf-standards.md` → the fetched page wins; flag the discrepancy
- If a URL is unreachable → fall back to snapshot tables and explicitly say: `⚠️ Could not reach IDP — using snapshot values, verify manually`

The URL registry is in `.github/wf-standards.md`. Always check it before answering a standards-related question.

---

### 15.3 Layer 1 — Build file as the dependency gate (Highest Leverage)

All WF apps use **Gradle** with an internal platform plugin that brings a version catalog. The plugin does the heavy lifting — Spring Boot, Resilience4j, CXF, Oracle JDBC, and all other platform-managed libraries arrive as catalog aliases. Copilot reads `build.gradle` and `settings.gradle` as live context.

**How the dependency model works:**

```
settings.gradle                     ← applies the WF platform plugin
    └─ brings libs.versions.toml    ← full version catalog (all approved aliases)
           └─ aliases resolved in build.gradle as libs.<alias>

build.gradle                        ← only lists extras NOT in the catalog
    └─ any dependency here with a hardcoded version = Copilot scrutiny required
```

**Canonical `settings.gradle`:**
```groovy
pluginManagement {
    repositories {
        // ALL plugin resolution through internal Artifactory — no Gradle Plugin Portal direct
        maven { url = "https://<your-artifactory-host>/artifactory/wf-libs-release" }
    }
}

plugins {
    // WF platform plugin — brings the full version catalog + all approved dependency aliases
    id("com.wellsfargo.platform") version "<platform-version>"   // verify version on IDP portal
}

dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS   // enforces no rogue repo declarations
    repositories {
        maven {
            url = uri("https://<your-artifactory-host>/artifactory/wf-libs-release")
            credentials { username = System.getenv("ARTIFACTORY_USER"); password = System.getenv("ARTIFACTORY_TOKEN") }
        }
        maven {
            url = uri("https://<your-artifactory-host>/artifactory/wf-libs-snapshot")
            credentials { username = System.getenv("ARTIFACTORY_USER"); password = System.getenv("ARTIFACTORY_TOKEN") }
        }
    }
}
```

**Canonical `build.gradle` — platform-managed dependencies:**
```groovy
plugins {
    alias(libs.plugins.spring.boot)       // resolved from WF catalog — no version needed here
    alias(libs.plugins.spring.dependency) // dependency management from catalog
}

dependencies {
    // ── Platform-managed (no version — catalog controls these) ─────────────
    implementation(libs.spring.boot.starter.web)
    implementation(libs.spring.boot.starter.jdbc)
    implementation(libs.resilience4j.spring.boot)
    implementation(libs.apache.cxf.spring.boot)
    implementation(libs.shedlock.spring)
    implementation(libs.lombok)
    runtimeOnly(libs.oracle.jdbc)

    testImplementation(libs.spring.boot.starter.test)
    testImplementation(libs.testcontainers.oracle)
    // ── END platform-managed ───────────────────────────────────────────────
}
```

**Canonical `build.gradle` — extra dependencies (Copilot gate applies here):**
```groovy
dependencies {
    // ── Platform-managed above ─────────────────────────────────────────────

    // ── Extra dependencies — NOT in WF catalog ────────────────────────────
    // RULE: every entry below must be IDP-verified before committing.
    // Copilot: fetch https://<your-idp-host>/catalog/approved-libraries
    //          and confirm each library + version before suggesting.

    implementation("some.approved:library:1.2.3")   // IDP approved YYYY-MM-DD — ticket: WF-XXXXX
}
```

**Copilot rules for `build.gradle`:**
- If a dependency can be expressed as `libs.<alias>` → always use the catalog alias, never a hardcoded coordinate
- If a library is not in the catalog → it is an "extra" → fetch IDP approved list before suggesting it
- Never add a `repositories {}` block inside `build.gradle` — `settings.gradle` owns all repo declarations
- Never suggest a version for a catalog-managed dependency — the catalog version is the approved version
- `FAIL_ON_PROJECT_REPOS` is enforced — any `repositories {}` in `build.gradle` will break the build

**Update discipline:** The platform plugin version in `settings.gradle` is the only version that matters for platform libs. When IDP releases a new platform version, update that one line — every catalog alias updates automatically.

---

### 15.4 Layer 2 — `wf-standards.md` Snapshot File (Fallback Cache)

Create a file at `.github/wf-standards.md` in the repo. Copilot reads all files in `.github/` as context. Paste a **curated snapshot** of the IDP standards that matter for this repo. You update this file when the portal changes — not every session.

```markdown
# WF Standards Snapshot
# Source: <IDP portal URL> | Last synced: YYYY-MM-DD | Owner: <your name>
# Confluence: <space/page link>

## Approved Library Versions (as of last sync)
- Spring Boot: 3.2.x
- Resilience4j: 2.x
- Apache CXF: 4.x
- ShedLock: 5.x
- Lombok: 1.18.x
- Testcontainers: 1.19.x

## Banned Libraries (IDP explicit deny list)
- Log4j 1.x (CVE)
- Spring Data JPA (not approved for this team — use Spring JDBC)
- OkHttp (not in Artifactory proxy — use Apache HttpClient 5)
- Guava versions < 32.x (CVE)

## Artifactory
- Release repo: https://<host>/artifactory/wf-libs-release
- Snapshot repo: https://<host>/artifactory/wf-libs-snapshot
- Mirror of: Maven Central, Spring Milestones, Apache releases
- Direct internet artifact fetch: BLOCKED by WF egress policy

## Naming Conventions (IDP Code Standards)
- Package root: com.wellsfargo.<lob>.<appname>
- Service classes: <Domain>Service (e.g. FraudDetectionService)
- Config classes: <Domain>Properties (record-based)
- REST controllers: <Domain>Controller
- DB mappers: <Domain>RowMapper

## Security & Compliance
- DCAM data classification must be documented in every service README
- PAA designation: confirm with security architect before exposing any endpoint externally
- Secrets: OpenShift Secrets only — never in application.yml, never in Git
- PII fields in logs: PROHIBITED — mask accountId trailing 4 digits only
- Dependency scanning: Dependabot + WF internal Veracode scan on every PR

## API Standards
- Internal APIs: REST over HTTPS, JSON, OpenAPI 3.x spec required
- Async contracts: AsyncAPI 2.x spec for Kafka topics
- SOAP: only for legacy Actimize integration — no new SOAP endpoints
- HTTP client timeouts: connectTimeout=2s, readTimeout=5s mandatory
```

---



Copilot has proxy access to internal URLs. Use it. Do not guess from training data or snapshot values when a live fetch is possible.

**When suggesting any new dependency:**
1. Fetch the approved libraries URL from the `wf-standards.md` URL registry
2. Confirm the library is listed and the version matches
3. Fetch the Artifactory browse URL to confirm the artifact exists in the internal repo
4. Only then suggest the dependency with the exact approved coordinate
5. If the fetch fails → fall back to `wf-standards.md` snapshot and flag: `⚠️ IDP unreachable — using snapshot, verify before committing`
6. Never suggest a direct Maven Central coordinate — catalog aliases or Artifactory URL only

**When generating PII-adjacent code (account numbers, SSNs, card numbers):**
- Fetch the DCAM classification page from the URL registry before generating
- Never log raw values — always mask: `accountId.replaceAll("(?<=.{4}).", "*")`
- Flag any `log.info(...)` that includes an unmasked sensitive field

**When generating new REST endpoints:**
- Fetch the PAA process page from the URL registry
- Flag if the endpoint could be externally reachable: `⚠️ PAA review required — see fetched policy`
- Include `@Operation` (OpenAPI) annotation stubs automatically

**When adding a library not found in the live IDP fetch:**
```
⚠️ COMPLIANCE PAUSE
Library: <n>
Fetched from: <idp-url>
Status: Not listed in approved libraries as of fetch
Action required:
  1. Confirm the fetch result is current (check page last-modified date)
  2. If still not listed, raise a library approval request before proceeding
  3. Do not add the dependency until approval is confirmed
  4. Once approved, update wf-standards.md snapshot with version + approval date
```

**When any fetched page contradicts the `wf-standards.md` snapshot:**
```
⚠️ SNAPSHOT DRIFT DETECTED
Snapshot says: <snapshot value>
IDP portal says: <fetched value>
Action: Use the fetched value. Update wf-standards.md to match.
```
---

### 15.5 Maintenance Cadence

| Trigger | Action |
|---|---|
| IDP portal version update | Update platform plugin version in `settings.gradle` + `wf-standards.md` sync date |
| New library approved by WF | Add to `wf-standards.md` approved list |
| Library banned / CVE issued | Add to banned list in `wf-standards.md`; remove from `build.gradle` extras block |
| DCAM / PAA policy change | Update compliance section in `wf-standards.md` |
| Quarterly review | Full re-sync of `wf-standards.md` against live IDP portal |

> **Rule of thumb:** `wf-standards.md` is a cache of the IDP portal. Treat it like a database cache — it needs periodic invalidation and refresh, not real-time sync.

---
-e 
*This file is the ground truth for every Copilot chat in this repository. Do not override these conventions without explicit team discussion.*
