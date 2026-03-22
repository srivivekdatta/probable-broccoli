package com.example.ifm.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;

/**
 * Micrometer metrics for IFM SOAP client.
 *
 * Exposed at: GET /actuator/prometheus
 *
 * Alert thresholds at 150 TPS:
 * ─────────────────────────────────────────────────────────────────────────────
 * Metric                              Warning        Critical
 * ─────────────────────────────────── ─────────────  ────────────────────────
 * ifm_soap_latency_ms (p99)           > 4000ms       > 7000ms
 * ifm_return_code{code="9"}           > 3/sec        > 7/sec   (2-5% of 150 TPS)
 * ifm_return_code{code="10"}          > 3/sec        > 7/sec
 * ifm_timeout_client_total            > 1/sec        > 4/sec
 * ifm_executor_rejected_total         sustained      any
 * ifm_fednow_failsafe_total           ANY → page     ANY → page
 * ifm_retry_scheduling_failure_total  ANY → alert    ANY → alert (data loss)
 */
@Slf4j
@Component
public class IFMMetricsRecorder {

    private final MeterRegistry registry;

    public IFMMetricsRecorder(MeterRegistry registry) {
        this.registry = registry;
    }

    public void recordLatency(String rail, long elapsedMs) {
        Timer.builder("ifm.soap.latency")
            .tag("rail", rail)
            .description("IFM SOAP call end-to-end latency in ms")
            .register(registry)
            .record(elapsedMs, TimeUnit.MILLISECONDS);
    }

    public void recordSuccess(String rail, String responseCode, double score) {
        Counter.builder("ifm.response.success")
            .tag("rail", rail)
            .tag("response_code", responseCode != null ? responseCode : "unknown")
            .register(registry)
            .increment();

        registry.summary("ifm.analytics.score", "rail", rail).record(score);
    }

    public void recordReturnCode(String rail, int returnCode) {
        Counter.builder("ifm.return.code")
            .tag("rail", rail)
            .tag("code", String.valueOf(returnCode))
            .description("IFM EHResult returnCode distribution — alert on 9 and 10")
            .register(registry)
            .increment();
    }

    public void recordTimeout(String rail) {
        Counter.builder("ifm.timeout.client")
            .tag("rail", rail)
            .description("Client-side async timeout (orTimeout fired before IFM responded)")
            .register(registry)
            .increment();
    }

    public void recordError(String rail, String errorType) {
        Counter.builder("ifm.error")
            .tag("rail", rail)
            .tag("type", errorType)
            .register(registry)
            .increment();
    }

    /**
     * Local executor queue was full — request could not be submitted to IFM.
     * Any sustained count here means thread pool is undersized for current TPS.
     */
    public void recordRejection(String rail) {
        Counter.builder("ifm.executor.rejected")
            .tag("rail", rail)
            .description("Requests rejected by local IFM thread pool — indicates undersizing")
            .register(registry)
            .increment();
        log.warn("[{}] METRIC: Executor rejection — review thread pool sizing " +
                 "(ifm.thread-pool.{}.max-size in application.yml)", rail, rail.toLowerCase());
    }

    /**
     * FedNow payment blocked due to IFM non-SUCCESS.
     * Any single occurrence should page on-call.
     */
    public void recordFedNowFailSafe(String failureStatus) {
        Counter.builder("ifm.fednow.failsafe")
            .tag("failure_status", failureStatus)
            .description("FedNow transactions blocked due to IFM non-SUCCESS — page on-call")
            .register(registry)
            .increment();
    }

    /**
     * Retry record could not be persisted — IFM profile update will be missed.
     * Any occurrence is a data integrity issue — alert immediately.
     */
    public void recordRetrySchedulingFailure(String rail) {
        Counter.builder("ifm.retry.scheduling.failure")
            .tag("rail", rail)
            .description("Retry record lost — IFM profile may be incomplete")
            .register(registry)
            .increment();
        log.error("[{}] CRITICAL: Retry scheduling failure — IFM retry record lost. " +
                  "Fraud profiles may be incomplete for this transaction.", rail);
    }
}
