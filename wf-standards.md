# WF Standards — Live Reference
# Owner: <your name / team>
#
# ── HOW COPILOT USES THIS FILE ───────────────────────────────────────────────
# Copilot is configured with an internal proxy and CAN fetch the URLs below
# at query time. This means:
#
#   1. LIVE FETCH — for any question touching standards, Copilot should fetch
#      the relevant URL before answering, not rely on the snapshot values below.
#
#   2. SNAPSHOT FALLBACK — the tables below are a last-resort cache for when
#      a URL is temporarily unreachable. Treat snapshot values as approximate.
#
#   3. CONFLICT RULE — if a fetched page contradicts a snapshot value below,
#      the fetched page wins. Flag the discrepancy and update the snapshot.
#
#   4. BEFORE ADDING ANY DEPENDENCY — fetch the approved library URL, confirm
#      the version is listed, then proceed. Never assume from the snapshot alone.
#
# ─────────────────────────────────────────────────────────────────────────────

---

## Live URL registry
# Copilot: fetch these URLs when the user's question touches the relevant domain.
# Always fetch before answering — do not guess from training data.

| Domain                    | Authoritative URL                                                   | Fetch when...                                      |
|---------------------------|---------------------------------------------------------------------|----------------------------------------------------|
| Approved libraries        | https://<your-idp-host>/catalog/approved-libraries                  | Any new dependency is being added                  |
| Banned libraries          | https://<your-idp-host>/catalog/banned-libraries                    | Any new dependency is being added                  |
| Artifactory browse        | https://<your-artifactory-host>/artifactory/wf-libs-release/        | Confirming an artifact exists in the internal repo |
| Maven search (internal)   | https://<your-artifactory-host>/ui/packages                         | Finding the exact available version of a lib       |
| DCAM classification guide | https://<your-confluence-host>/display/<space>/DCAM+Classification  | Any code touches PII, account data, or payments    |
| PAA designation process   | https://<your-confluence-host>/display/<space>/PAA+Process          | Any new external-facing endpoint is being created  |
| Code standards            | https://<your-confluence-host>/display/<space>/Coding+Standards     | Naming, structure, or API design questions         |
| Pipeline templates        | https://<your-idp-host>/catalog/pipeline-templates                  | Any CI/CD or Harness pipeline work                 |
| Security scanning policy  | https://<your-confluence-host>/display/<space>/Security+Scanning    | Veracode, Dependabot, or CVE remediation questions |
| Secret management         | https://<your-confluence-host>/display/<space>/Secret+Management    | Any question about credentials or config           |
| OpenShift standards       | https://<your-confluence-host>/display/<space>/OpenShift+Standards  | Pod config, resource limits, probe setup           |

# Replace all <placeholder> values with your actual internal hostnames.
# These URLs are internal-only and reachable via the configured Copilot proxy.

---

---

## Build system

All WF apps use **Gradle** with a central WF platform plugin applied in `settings.gradle`.

```
Plugin ID : com.wellsfargo.platform  (replace with actual plugin ID)
Version   : <platform-version>       (verify current version on IDP portal)
```

The plugin brings a **version catalog** (`libs.versions.toml`) that owns all platform-managed dependency versions. You do not specify versions for catalog-managed libs in `build.gradle` — the catalog is the single source of truth.

---

## Platform-managed dependencies (catalog aliases)
# Copilot: use libs.<alias> syntax for these — never hardcode a version.
# The alias list below mirrors what the WF catalog exposes. Verify aliases
# against the live catalog if in doubt (fetch Artifactory or IDP portal).

| Catalog alias                      | Library                        | Notes                              |
|------------------------------------|--------------------------------|------------------------------------|
| `libs.spring.boot.starter.web`     | Spring Boot Web                | Version controlled by platform     |
| `libs.spring.boot.starter.jdbc`    | Spring Boot JDBC               | Version controlled by platform     |
| `libs.spring.boot.starter.test`    | Spring Boot Test               | testImplementation scope           |
| `libs.spring.cloud.config`         | Spring Cloud Config Client     | Version controlled by platform     |
| `libs.resilience4j.spring.boot`    | Resilience4j Spring Boot       | CB + Retry + TimeLimiter           |
| `libs.apache.cxf.spring.boot`      | Apache CXF Spring Boot         | JAX-WS SOAP client                 |
| `libs.shedlock.spring`             | ShedLock Spring                | Use JdbcLockProvider               |
| `libs.lombok`                      | Lombok                         | compileOnly + annotationProcessor  |
| `libs.oracle.jdbc`                 | Oracle JDBC (ojdbc11)          | runtimeOnly scope                  |
| `libs.micrometer.prometheus`       | Micrometer Prometheus registry | runtimeOnly scope                  |
| `libs.testcontainers.oracle`       | Testcontainers Oracle XE       | testImplementation scope           |
| `libs.testcontainers.kafka`        | Testcontainers Kafka           | testImplementation scope           |

> ⚠️ Alias names above are representative — replace with exact alias names from your `libs.versions.toml`.
> Copilot: if an alias is not in this table, fetch the IDP catalog page to confirm before suggesting.

---

## Extra dependencies (added directly in build.gradle)
# These are NOT in the WF catalog. Every entry requires IDP approval.
# Copilot: fetch approved libraries URL before suggesting any of these.
# Format: implementation("group:artifact:version") // IDP approved YYYY-MM-DD

| Library                  | Approved Version | IDP approval date | Notes                          |
|--------------------------|-----------------|-------------------|--------------------------------|
| (add as approved)        |                 |                   |                                |

> ⚠️ Versions above are placeholders — replace with exact IDP-approved versions on first sync.

---

## Banned / Denied Libraries

| Library              | Reason                                      |
|----------------------|---------------------------------------------|
| Log4j 1.x            | Critical CVE — prohibited enterprise-wide   |
| Spring Data JPA      | Not approved for this team — Spring JDBC only |
| OkHttp               | Not in Artifactory proxy — use Apache HttpClient 5 |
| Guava < 32.x         | Known CVEs in older versions                |
| Jackson < 2.15.x     | Deserialization CVEs                        |
| Commons-text < 1.10  | CVE-2022-42889 (Text4Shell)                 |
| Bouncy Castle < 1.70 | Cryptographic vulnerabilities               |

> If a library you need is not in either list, **halt and check the IDP portal before adding it**.

---

## Artifactory Configuration

```
Release repo  : https://<artifactory-host>/artifactory/wf-libs-release
Snapshot repo : https://<artifactory-host>/artifactory/wf-libs-snapshot
```

- All artifact and plugin fetches **must** route through Artifactory — direct Gradle Plugin Portal, Maven Central, or JCenter access is blocked by WF egress policy.
- `pluginManagement` in `settings.gradle` must point to Artifactory — never `gradlePluginPortal()`.
- `dependencyResolutionManagement` uses `FAIL_ON_PROJECT_REPOS` — any `repositories {}` block in `build.gradle` breaks the build intentionally.
- Artifactory credentials via environment variables (`ARTIFACTORY_USER`, `ARTIFACTORY_TOKEN`) injected by OpenShift secrets or GitHub Actions secrets — never hardcoded in `settings.gradle`.
- Never add `mavenCentral()`, `jcenter()`, or `google()` to any `repositories` block — all of these are proxied through the Artifactory internal mirror.

---

## Naming Conventions (IDP Code Standards)

```
Package root     : com.wellsfargo.<lob>.<appname>
                   e.g. com.wellsfargo.fraud.ifmrouter

Service classes  : <Domain>Service
                   e.g. FraudDetectionService, PaymentDispositionService

Config records   : <Domain>Properties
                   e.g. IfmProperties, KafkaConsumerProperties

Controllers      : <Domain>Controller (internal APIs only)

DB mappers       : <Domain>RowMapper
                   e.g. FraudCaseRowMapper

Kafka topics     : wf.<lob>.<domain>.<event>.<env>
                   e.g. wf.fraud.payment.disposition.prod

Scheduler beans  : <Domain>SchedulerJob
                   e.g. FraudRetrySchedulerJob

Exception types  : <Domain>Exception
                   e.g. FraudPipelineException, EnrichmentTimeoutException
```

---

## Security & Compliance

### DCAM (Data Classification & Management)
- Every service README must document the DCAM data classification of data it handles.
- Classifications: Public / Internal / Confidential / Restricted — most fraud data is **Restricted**.
- Restricted data must be encrypted at rest and in transit; log masking is mandatory.

### PAA (Publicly Accessible Application)
- Any service with an externally reachable endpoint must be designated PAA.
- PAA designation requires sign-off from the Security Architect before go-live.
- Copilot rule: flag any new `@RestController` endpoint and ask if PAA review is needed.

### PII & Sensitive Field Logging — PROHIBITED patterns
```java
// ❌ NEVER — raw account number in logs
log.info("Processing account: {}", accountId);

// ✅ ALWAYS — mask to last 4 digits
log.info("Processing account: {}", mask(accountId));

// Masking utility (place in shared logging util)
public static String mask(String value) {
    if (value == null || value.length() <= 4) return "****";
    return "*".repeat(value.length() - 4) + value.substring(value.length() - 4);
}
```

Sensitive fields that must always be masked: `accountId`, `cardNumber`, `ssn`, `routingNumber`, `iban`, `customerId`.

### Secret Management
- Secrets via **OpenShift Secrets** mounted as env vars — zero exceptions.
- Never in `application.yml`, `bootstrap.yml`, or any file committed to Git.
- Spring Cloud Config may hold non-secret config values only.
- Rotate secrets via the IDP-approved Vault integration or OpenShift secret rotation policy.

### Dependency Scanning
- Dependabot enabled on all repos — PRs for vulnerable deps must be actioned within SLA.
- Veracode SAST scan runs on every PR via GitHub Actions — merge blocked on Critical/High findings.
- OWASP Dependency-Check integrated in Maven build (`verify` phase).

---

## API Standards

| Type | Standard | Notes |
|------|----------|-------|
| Internal REST | OpenAPI 3.x spec | `openapi.yaml` in `/docs` — required for every service |
| Async / Event | AsyncAPI 2.x spec | Required for every Kafka topic produced/consumed |
| SOAP | Legacy Actimize only | No new SOAP endpoints — CXF client usage only |
| HTTP timeouts | connectTimeout=2s, readTimeout=5s | Mandatory — configure via `@ConfigurationProperties` |
| Versioning | URI versioning: `/v1/`, `/v2/` | No header-based versioning |
| Error format | RFC 7807 Problem Details | `application/problem+json` |

---

## CI/CD Pipeline Standards

- **GitHub Actions**: use WF-approved reusable workflows from the central template repo.
  - Template repo: `github.wellsfargo.com/wf-platform/pipeline-templates`
- **Harness**: all deployments to non-local environments go through Harness pipelines.
  - No direct `kubectl apply` or `oc apply` in production — Harness is the gate.
- **Branch strategy**: trunk-based development; feature branches max 2-day lifetime.
- **PR requirements**: 2 approvals, passing Veracode scan, passing integration tests tagged `@Tag("integration")`.
- **Artifact promotion**: `wf-libs-snapshot` → `wf-libs-release` via Harness promotion pipeline only.

---

## Sync Changelog

| Date | Changed by | What changed |
|------|-----------|--------------|
| YYYY-MM-DD | <name> | Initial snapshot from IDP portal |

