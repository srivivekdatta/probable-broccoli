# IFM SOAP Async Client

Async Spring Boot **3.x** client for NICE Actimize IFM-X 10.3.0 SOAP integration.  
Built for **150 TPS** with **FedNow fail-safe** (never skip IFM, block on any failure).

---

## Stack

| Component | Version | Note |
|-----------|---------|------|
| Spring Boot | 3.2.x | Jakarta EE |
| Apache CXF | **4.0.x** | Must be 4.x — CXF 3.x uses javax, incompatible with Boot 3 |
| Resilience4j | 2.2.x | Already in your project — retry only, no circuit breaker |
| Micrometer | Boot-managed | Prometheus endpoint |
| Java | 17 | Records + switch expressions used |

---

## Project Structure

```
src/main/java/com/example/ifm/
├── client/
│   └── IFMAsyncClient.java          ← Core — CompletableFuture wrapping CXF
├── config/
│   ├── IFMClientConfig.java         ← CXF bean, timeouts, auth, SSL
│   └── IFMThreadPoolConfig.java     ← 3 pools (ACH/Wire/FedNow), 150 TPS sized
├── handler/
│   └── IFMResponseHandler.java      ← EHResult returnCode → IFMResult
├── metrics/
│   └── IFMMetricsRecorder.java      ← Micrometer counters + timers
├── model/
│   ├── IFMResult.java               ← Typed result + ResendStrategy
│   └── IFMRetryRecord.java          ← Retry queue entity
└── retry/
    └── IFMRetryService.java         ← Offline retry, 2hr delay, resendFailureInd
```

---

## Setup — 4 Steps

### Step 1 — Get the WSDL

```bash
curl "http://[AIS_HOST]:[AIS_PORT]/eh/service/EventHandlerService?wsdl" \
     -o src/main/resources/wsdl/EventHandlerService.wsdl
```

### Step 2 — Generate stubs

```bash
./gradlew generateCodeFromWsdl
```

Generated classes land in `build/generated-sources/cxf/` under package `com.example.ifm.generated`.

### Step 3 — Wire generated types

Every placeholder is marked with `// TODO: generated type`. Files to update:

| File | Replace |
|------|---------|
| `IFMClientConfig.java` | `EventHandlerService`, `EHProxy` |
| `IFMAsyncClient.java` | All `FF_WS_evaluate*Request/Response`, port method names |
| `IFMResponseHandler.java` | TupleType casts in `extractResponseCode()` etc. |
| `IFMRetryService.java` | Type routing in `processRecord()` + `resubmitToIFM()` |
| `IFMAsyncClientTest.java` | `EHResult`, mock types in helper methods |

**Important — Jakarta vs javax:**  
`IFMClientConfig.java` uses `import jakarta.xml.ws.BindingProvider`.  
CXF 4.x is required. If you see `javax.xml.ws does not exist`, you have CXF 3.x.

### Step 4 — Configure

```yaml
# application.yml — or set env vars
ifm:
  endpoint:
    url: http://your-ais-host:2347/eh/service/EventHandlerService
  auth:
    token: your-auth-token        # IFM header-based auth
  timeouts:
    connect-ms: 3000
    receive-ms: 8000
    async-timeout-ms: 9000        # Slightly above receive-ms
```

```bash
# Or env vars
export IFM_AIS_HOST=your-ais-host
export IFM_AIS_PORT=2347
export IFM_AUTH_TOKEN=your-token
export IFM_SSL_ENABLED=false
```

---

## FedNow Fail-Safe Policy

FedNow uses `FF_WS_evaluateGeneric_V22` (no dedicated FedNow method in IFM).

| IFM Result | FedNow | ACH / Wire |
|-----------|--------|-----------|
| returnCode=0, Approve | Approve | Approve |
| returnCode=0, Decline | Decline | Decline |
| returnCode=9 (Timeout in AIS) | **BLOCK** + retry | Upstream decides |
| returnCode=10 (Thread Pool Exhausted) | **BLOCK** + retry | Upstream decides |
| Client-side timeout | **BLOCK** + retry | Upstream decides |
| SOAP fault / exception | **BLOCK** + retry | Upstream decides |

**No circuit breaker for FedNow.** Retry is always scheduled even on BLOCK:
- Post-facto alert generation if fraud detected
- IFM profile update for future scoring accuracy

Upstream pipeline pattern:
```java
IFMResult result = ifmAsyncClient.evaluateFedNowAsync(request).get();
if (!result.isSuccess()) {
    return FraudDecision.block("IFM unavailable — fail-safe");
}
```

---

## Thread Pool Sizing (150 TPS)

```
threads_needed = TPS × avg_response_seconds
At 150 TPS, ~300ms avg → 45 threads steady state
2× spike headroom     → 90 threads
Split across 3 rails proportionally
```

| Pool | Core | Max | Queue |
|------|------|-----|-------|
| `achIfmExecutor` | 30 | 60 | 300 |
| `wireIfmExecutor` | 20 | 40 | 200 |
| `fedNowIfmExecutor` | 40 | 80 | 150 |

Tune via `ifm.thread-pool.*` in `application.yml`.

---

## ReturnCode Reference

| Code | Status | resendDueToFailureInd | AIS processed? |
|------|--------|----------------------|----------------|
| 0 | SUCCESS | N/A | Yes |
| 9 | TIMEOUT_IN_AIS | **true** | Maybe |
| 10 | THREAD_POOL_EXHAUSTED | **false** | No |
| other | ERROR | **false** | No |
| (no response) | CLIENT_TIMEOUT | **true** | Unknown |

Source: IFM-X 10.3.0 Implementer Guide, p.13

---

## Retry Queue

Minimum 2-hour delay before retry (per Actimize recommendation).  
Scheduled at 2 AM daily — adjust `ifm.retry.cron` in `application.yml`.

**Production TODO** — replace in-memory list in `IFMRetryService` with:
- JPA entity + repository ← recommended
- Redis sorted set
- Kafka delayed topic

---

## Alert Thresholds (150 TPS)

| Metric | Warning | Critical |
|--------|---------|----------|
| `ifm_soap_latency_ms` p99 | >4000ms | >7000ms |
| `ifm_return_code{code="9"}` | >3/sec | >7/sec |
| `ifm_return_code{code="10"}` | >3/sec | >7/sec |
| `ifm_timeout_client_total` | >1/sec | >4/sec |
| `ifm_executor_rejected_total` | sustained | any |
| `ifm_fednow_failsafe_total` | **page** | **page** |
| `ifm_retry_scheduling_failure_total` | alert | alert |

---

## Renaming the Package

```bash
find src -name "*.java" -exec \
  sed -i 's/com\.example\.ifm/com.wellsfargo.fraud.ifm/g' {} \;

find src -type d -name "example" -exec \
  mv {} wellsfargo \;
```
