package com.example.ifm.client;

import com.example.ifm.handler.IFMResponseHandler;
import com.example.ifm.metrics.IFMMetricsRecorder;
import com.example.ifm.model.IFMResult;
import com.example.ifm.retry.IFMRetryService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/**
 * Async IFM SOAP client — Option B (CompletableFuture wrapping sync CXF calls).
 *
 * Why Option B (not Option A async binding):
 *   Option A (enableAsyncMapping in bindings.xml) threw issues during generation.
 *   Option B wraps the synchronous CXF stub call in supplyAsync() with a
 *   dedicated thread pool per rail. Behaviorally identical at runtime.
 *
 * Design decisions at 150 TPS:
 * ─────────────────────────────────────────────────────────────────────────────
 * 1. One Executor per rail — ACH volume cannot starve FedNow threads.
 * 2. RejectedExecutionException (executor queue full) → THREAD_POOL_EXHAUSTED.
 * 3. TimeoutException (orTimeout fired)              → CLIENT_TIMEOUT.
 * 4. No CircuitBreaker — FedNow cannot be dropped or skipped.
 * 5. FedNow fail-safe: any non-SUCCESS → upstream pipeline BLOCKS transaction.
 *    Retry is still scheduled for post-facto alert + IFM profile update.
 *
 * ─── Replace generated type placeholders after wsdl2java ─────────────────────
 * Files to update after running ./gradlew generateCodeFromWsdl:
 *
 *   Replace                              With (from generated package)
 *   ─────────────────────────────────    ──────────────────────────────────────
 *   EHProxy                              com.example.ifm.generated.EHProxy
 *   FF_WS_evaluateACH_V13Request         com.example.ifm.generated.FF_WS_evaluateACH_V13Request
 *   FF_WS_evaluateACH_V13Response        com.example.ifm.generated.FF_WS_evaluateACH_V13Response
 *   FF_WS_evaluateWire_V14Request        com.example.ifm.generated.FF_WS_evaluateWire_V14Request
 *   FF_WS_evaluateWire_V14Response       com.example.ifm.generated.FF_WS_evaluateWire_V14Response
 *   FF_WS_evaluateGeneric_V22Request     com.example.ifm.generated.FF_WS_evaluateGeneric_V22Request
 *   FF_WS_evaluateGeneric_V22Response    com.example.ifm.generated.FF_WS_evaluateGeneric_V22Response
 *
 * Port method names (check generated EventHandlerService class for exact names):
 *   ifmPort.fFWSEvaluateACHV13(request)
 *   ifmPort.fFWSEvaluateWireV14(request)
 *   ifmPort.fFWSEvaluateGenericV22(request)   ← used for FedNow
 *
 * Response accessors (check generated response class):
 *   response.getFFWSEvaluateACHV13Return()    → EHResult
 *   response.getAchOut()                      → TupleType
 * ─────────────────────────────────────────────────────────────────────────────
 */
@Slf4j
@Service
public class IFMAsyncClient {

    public static final String RAIL_ACH    = "ACH";
    public static final String RAIL_WIRE   = "WIRE";
    public static final String RAIL_FEDNOW = "FEDNOW";

    private final EHProxy ifmPort;                    // TODO: generated type
    private final IFMResponseHandler responseHandler;
    private final IFMRetryService retryService;
    private final IFMMetricsRecorder metrics;

    private final Executor achExecutor;
    private final Executor wireExecutor;
    private final Executor fedNowExecutor;

    @Value("${ifm.timeouts.async-timeout-ms:9000}")
    private long asyncTimeoutMs;

    public IFMAsyncClient(
            EHProxy ifmPort,
            IFMResponseHandler responseHandler,
            IFMRetryService retryService,
            IFMMetricsRecorder metrics,
            @Qualifier("achIfmExecutor")    Executor achExecutor,
            @Qualifier("wireIfmExecutor")   Executor wireExecutor,
            @Qualifier("fedNowIfmExecutor") Executor fedNowExecutor) {

        this.ifmPort         = ifmPort;
        this.responseHandler = responseHandler;
        this.retryService    = retryService;
        this.metrics         = metrics;
        this.achExecutor     = achExecutor;
        this.wireExecutor    = wireExecutor;
        this.fedNowExecutor  = fedNowExecutor;
    }

    // ─── ACH ─────────────────────────────────────────────────────────────────

    public CompletableFuture<IFMResult> evaluateACHAsync(
            FF_WS_evaluateACH_V13Request request) {   // TODO: generated type

        return executeAsync(
            RAIL_ACH,
            achExecutor,
            () -> {
                // TODO: replace with actual generated port call + response accessors
                FF_WS_evaluateACH_V13Response response =
                    ifmPort.fFWSEvaluateACHV13(request);
                return responseHandler.handle(
                    response.getFFWSEvaluateACHV13Return(),   // EHResult
                    response.getAchOut(),                     // TupleType
                    RAIL_ACH);
            },
            request,
            false   // ACH: non-SUCCESS → upstream decides (not auto-block)
        );
    }

    // ─── Wire ─────────────────────────────────────────────────────────────────

    public CompletableFuture<IFMResult> evaluateWireAsync(
            FF_WS_evaluateWire_V14Request request) {  // TODO: generated type

        return executeAsync(
            RAIL_WIRE,
            wireExecutor,
            () -> {
                FF_WS_evaluateWire_V14Response response =
                    ifmPort.fFWSEvaluateWireV14(request);
                return responseHandler.handle(
                    response.getFFWSEvaluateWireV14Return(),
                    response.getWireOut(),
                    RAIL_WIRE);
            },
            request,
            false   // Wire: non-SUCCESS → upstream decides
        );
    }

    // ─── FedNow ───────────────────────────────────────────────────────────────
    //
    // No dedicated FedNow method in IFM — uses FF_WS_evaluateGeneric_V22.
    // failSafeBlock=true: any non-SUCCESS causes upstream to BLOCK the payment.
    // We never skip IFM scoring for FedNow. No circuit breaker.

    public CompletableFuture<IFMResult> evaluateFedNowAsync(
            FF_WS_evaluateGeneric_V22Request request) {  // TODO: generated type

        return executeAsync(
            RAIL_FEDNOW,
            fedNowExecutor,
            () -> {
                FF_WS_evaluateGeneric_V22Response response =
                    ifmPort.fFWSEvaluateGenericV22(request);
                return responseHandler.handle(
                    response.getFFWSEvaluateGenericV22Return(),
                    response.getCustomOut(),
                    RAIL_FEDNOW);
            },
            request,
            true    // FedNow: non-SUCCESS → ALWAYS signal upstream to BLOCK
        );
    }

    // ─── Core async template ──────────────────────────────────────────────────

    /**
     * Wraps a synchronous CXF SOAP call in a CompletableFuture.
     *
     * Handles all failure modes:
     *   - RejectedExecutionException → executor queue full → THREAD_POOL_EXHAUSTED
     *   - TimeoutException           → orTimeout fired    → CLIENT_TIMEOUT
     *   - Any other exception        → CXF/network error  → SOAP_FAULT
     *   - EHResult returnCode 9/10   → handled by IFMResponseHandler
     *
     * @param rail          Rail name (ACH / WIRE / FEDNOW)
     * @param executor      Rail-specific thread pool
     * @param ifmCall       The synchronous CXF SOAP call
     * @param originalReq   Original request object (serialized for retry queue)
     * @param failSafeBlock If true, non-SUCCESS result is logged as fail-safe
     *                      so upstream pipeline knows to BLOCK (FedNow only)
     */
    private CompletableFuture<IFMResult> executeAsync(
            String rail,
            Executor executor,
            Supplier<IFMResult> ifmCall,
            Object originalReq,
            boolean failSafeBlock) {

        long startMs = System.currentTimeMillis();

        // ── Thread pool rejection — handle BEFORE submitting ──────────────────
        // supplyAsync() itself throws RejectedExecutionException synchronously
        // if the executor queue is full — catch it here.
        CompletableFuture<IFMResult> future;
        try {
            future = CompletableFuture.supplyAsync(() -> {
                try {
                    return ifmCall.get();
                } catch (Exception ex) {
                    // Exception thrown inside the worker thread
                    log.error("[{}] Exception inside IFM SOAP call: {}", rail, ex.getMessage(), ex);
                    return IFMResult.soapFault(ex.getMessage(), rail);
                }
            }, executor);

        } catch (RejectedExecutionException ex) {
            log.error("[{}] Executor queue full — RejectedExecutionException. " +
                      "Treating as THREAD_POOL_EXHAUSTED, scheduling retry.", rail);
            metrics.recordRejection(rail);

            IFMResult result = IFMResult.threadPoolExhausted(
                    "Local executor queue full", rail);

            scheduleRetry(originalReq, result, rail);
            return CompletableFuture.completedFuture(
                    applyFailSafe(result, failSafeBlock, rail));
        }

        // ── Async timeout + result/exception handling ─────────────────────────
        return future
            .orTimeout(asyncTimeoutMs, TimeUnit.MILLISECONDS)
            .handle((result, ex) -> {

                long elapsedMs = System.currentTimeMillis() - startMs;
                metrics.recordLatency(rail, elapsedMs);

                if (ex instanceof TimeoutException) {
                    log.warn("[{}] Client-side timeout after {}ms — IFM state unknown. " +
                             "Scheduling retry with failureInd=true.", rail, elapsedMs);
                    metrics.recordTimeout(rail);
                    IFMResult timeoutResult = IFMResult.clientTimeout(rail);
                    scheduleRetry(originalReq, timeoutResult, rail);
                    return applyFailSafe(timeoutResult, failSafeBlock, rail);
                }

                if (ex != null) {
                    log.error("[{}] Unexpected exception after {}ms: {}", rail, elapsedMs, ex.getMessage(), ex);
                    metrics.recordError(rail, ex.getClass().getSimpleName());
                    IFMResult faultResult = IFMResult.soapFault(ex.getMessage(), rail);
                    scheduleRetry(originalReq, faultResult, rail);
                    return applyFailSafe(faultResult, failSafeBlock, rail);
                }

                // Normal result — check if retry is needed
                if (result.requiresRetry()) {
                    log.warn("[{}] IFM non-SUCCESS status={} returnCode={} — scheduling retry.",
                            rail, result.getStatus(), result.getReturnCode());
                    scheduleRetry(originalReq, result, rail);
                }

                return applyFailSafe(result, failSafeBlock, rail);
            });
    }

    /**
     * For FedNow fail-safe: logs a warning so the upstream pipeline can
     * identify that the IFMResult is non-SUCCESS and must result in a BLOCK.
     *
     * The IFMResult object itself is returned unchanged — the BLOCK decision
     * lives in the pipeline layer, not here. This keeps IFMAsyncClient
     * unaware of business logic.
     *
     * Upstream pattern (in your pipeline/orchestration layer):
     *   IFMResult result = ifmAsyncClient.evaluateFedNowAsync(req).get();
     *   if (!result.isSuccess()) {
     *       return FraudDecision.block("IFM unavailable — fail-safe");
     *   }
     */
    private IFMResult applyFailSafe(IFMResult result, boolean failSafeBlock, String rail) {
        if (failSafeBlock && !result.isSuccess()) {
            log.error("[{}] FAIL-SAFE: IFM returned non-SUCCESS (status={}, returnCode={}) — " +
                      "upstream MUST block this transaction. ResendStrategy={}",
                      rail, result.getStatus(), result.getReturnCode(),
                      result.getResendStrategy());
            metrics.recordFedNowFailSafe(result.getStatus().name());
        }
        return result;
    }

    private void scheduleRetry(Object request, IFMResult result, String rail) {
        try {
            retryService.schedule(request, result, rail);
        } catch (Exception ex) {
            // Retry scheduling MUST NOT throw — log and continue.
            // A failure here means a retry record is lost — alert on this metric.
            log.error("[{}] CRITICAL — failed to schedule retry. Retry record lost! " +
                      "IFM profiles may be incomplete. Error: {}", rail, ex.getMessage(), ex);
            metrics.recordRetrySchedulingFailure(rail);
        }
    }
}
