package com.example.ifm;

import com.example.ifm.client.IFMAsyncClient;
import com.example.ifm.handler.IFMResponseHandler;
import com.example.ifm.metrics.IFMMetricsRecorder;
import com.example.ifm.model.IFMResult;
import com.example.ifm.retry.IFMRetryService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * Unit tests for IFMAsyncClient.
 *
 * ─── Replace placeholder types after wsdl2java ───────────────────────────────
 * EHProxy, FF_WS_evaluate*, EHResult are placeholders.
 * After generating stubs, update:
 *   - @Mock EHProxy ifmPort
 *   - All mock() calls for request/response types
 *   - Port method calls: ifmPort.fFWSEvaluateACHV13(...)
 *   - Response accessor calls: response.getFFWSEvaluateACHV13Return()
 * ─────────────────────────────────────────────────────────────────────────────
 *
 * Test strategy:
 *   - Mock EHProxy — no real network calls
 *   - Each returnCode scenario: 0, 9, 10, other
 *   - Client timeout scenario
 *   - FedNow fail-safe: all non-SUCCESS must not be success
 *   - Retry scheduling verified via Mockito.verify()
 */
@ExtendWith(MockitoExtension.class)
class IFMAsyncClientTest {

    @Mock private EHProxy ifmPort;           // TODO: generated type
    @Mock private IFMRetryService retryService;

    private IFMAsyncClient asyncClient;
    private IFMMetricsRecorder metrics;
    private Executor testExecutor;

    @BeforeEach
    void setUp() {
        metrics = new IFMMetricsRecorder(new SimpleMeterRegistry());
        IFMResponseHandler responseHandler = new IFMResponseHandler(metrics);
        testExecutor = Executors.newFixedThreadPool(10);

        asyncClient = new IFMAsyncClient(
            ifmPort,
            responseHandler,
            retryService,
            metrics,
            testExecutor,   // achIfmExecutor
            testExecutor,   // wireIfmExecutor
            testExecutor    // fedNowIfmExecutor
        );
    }

    // ─── IFMResult model ──────────────────────────────────────────────────────

    @Nested
    @DisplayName("IFMResult model")
    class IFMResultModelTests {

        @Test
        @DisplayName("SUCCESS → isSuccess, isApprove, no retry")
        void successApprove() {
            IFMResult r = IFMResult.success(null, "Approve", "TXN-1", false, 150.0, "ACH");
            assertThat(r.isSuccess()).isTrue();
            assertThat(r.isApprove()).isTrue();
            assertThat(r.isDecline()).isFalse();
            assertThat(r.requiresRetry()).isFalse();
            assertThat(r.getResendStrategy()).isEqualTo(IFMResult.ResendStrategy.NO_RESEND);
        }

        @Test
        @DisplayName("SUCCESS → isDecline")
        void successDecline() {
            IFMResult r = IFMResult.success(null, "Decline", "TXN-2", true, 850.0, "WIRE");
            assertThat(r.isSuccess()).isTrue();
            assertThat(r.isDecline()).isTrue();
            assertThat(r.isApprove()).isFalse();
        }

        @Test
        @DisplayName("TIMEOUT_IN_AIS → requiresRetry, resend WITH_FAILURE_IND_TRUE")
        void timeoutInAIS() {
            IFMResult r = IFMResult.timeoutInAIS("Timeout", "ACH");
            assertThat(r.isSuccess()).isFalse();
            assertThat(r.requiresRetry()).isTrue();
            assertThat(r.getReturnCode()).isEqualTo(9);
            assertThat(r.getResendStrategy())
                .isEqualTo(IFMResult.ResendStrategy.WITH_FAILURE_IND_TRUE);
        }

        @Test
        @DisplayName("THREAD_POOL_EXHAUSTED → requiresRetry, resend WITH_FAILURE_IND_FALSE")
        void threadPoolExhausted() {
            IFMResult r = IFMResult.threadPoolExhausted("TPE", "WIRE");
            assertThat(r.requiresRetry()).isTrue();
            assertThat(r.getReturnCode()).isEqualTo(10);
            assertThat(r.getResendStrategy())
                .isEqualTo(IFMResult.ResendStrategy.WITH_FAILURE_IND_FALSE);
        }

        @Test
        @DisplayName("CLIENT_TIMEOUT → requiresRetry, resend WITH_FAILURE_IND_TRUE")
        void clientTimeout() {
            IFMResult r = IFMResult.clientTimeout("FEDNOW");
            assertThat(r.requiresRetry()).isTrue();
            assertThat(r.getResendStrategy())
                .isEqualTo(IFMResult.ResendStrategy.WITH_FAILURE_IND_TRUE);
        }

        @Test
        @DisplayName("ERROR → requiresRetry, resend WITH_FAILURE_IND_FALSE")
        void error() {
            IFMResult r = IFMResult.error(500, "Internal error", "detail", "ACH");
            assertThat(r.requiresRetry()).isTrue();
            assertThat(r.getReturnCode()).isEqualTo(500);
            assertThat(r.getResendStrategy())
                .isEqualTo(IFMResult.ResendStrategy.WITH_FAILURE_IND_FALSE);
        }

        @Test
        @DisplayName("SOAP_FAULT → no retry (config/network issue)")
        void soapFault() {
            IFMResult r = IFMResult.soapFault("Connection refused", "FEDNOW");
            assertThat(r.isSuccess()).isFalse();
            // SOAP_FAULT does NOT require retry (it's not in requiresRetry() cases)
            // It IS scheduled for retry from IFMAsyncClient.scheduleRetry() though —
            // because we still want IFM profile updated post-facto for FedNow.
            assertThat(r.getResendStrategy())
                .isEqualTo(IFMResult.ResendStrategy.NO_RESEND);
        }
    }

    // ─── ACH EHResult scenarios ───────────────────────────────────────────────

    @Nested
    @DisplayName("ACH — EHResult returnCode scenarios")
    class AchReturnCodeTests {

        @Test
        @DisplayName("returnCode=0 → SUCCESS, no retry scheduled")
        void returnCode0() throws Exception {
            EHResult ehResult = ehResult(0, "Success", null);
            FF_WS_evaluateACH_V13Response response = mockAchResponse(ehResult, new Object());
            when(ifmPort.fFWSEvaluateACHV13(any())).thenReturn(response);

            IFMResult result = asyncClient
                .evaluateACHAsync(new FF_WS_evaluateACH_V13Request())
                .get(5, TimeUnit.SECONDS);

            assertThat(result.isSuccess()).isTrue();
            verify(retryService, never()).schedule(any(), any(), any());
        }

        @Test
        @DisplayName("returnCode=9 → TIMEOUT_IN_AIS, retry scheduled with failureInd=true")
        void returnCode9() throws Exception {
            EHResult ehResult = ehResult(9, "Timeout", null);
            FF_WS_evaluateACH_V13Response response = mockAchResponse(ehResult, null);
            when(ifmPort.fFWSEvaluateACHV13(any())).thenReturn(response);

            IFMResult result = asyncClient
                .evaluateACHAsync(new FF_WS_evaluateACH_V13Request())
                .get(5, TimeUnit.SECONDS);

            assertThat(result.getStatus()).isEqualTo(IFMResult.Status.TIMEOUT_IN_AIS);
            assertThat(result.getResendStrategy())
                .isEqualTo(IFMResult.ResendStrategy.WITH_FAILURE_IND_TRUE);
            verify(retryService).schedule(any(), eq(result), eq(IFMAsyncClient.RAIL_ACH));
        }

        @Test
        @DisplayName("returnCode=10 → THREAD_POOL_EXHAUSTED, retry scheduled with failureInd=false")
        void returnCode10() throws Exception {
            EHResult ehResult = ehResult(10, "Thread pool exhausted", null);
            FF_WS_evaluateACH_V13Response response = mockAchResponse(ehResult, null);
            when(ifmPort.fFWSEvaluateACHV13(any())).thenReturn(response);

            IFMResult result = asyncClient
                .evaluateACHAsync(new FF_WS_evaluateACH_V13Request())
                .get(5, TimeUnit.SECONDS);

            assertThat(result.getStatus()).isEqualTo(IFMResult.Status.THREAD_POOL_EXHAUSTED);
            assertThat(result.getResendStrategy())
                .isEqualTo(IFMResult.ResendStrategy.WITH_FAILURE_IND_FALSE);
            verify(retryService).schedule(any(), eq(result), eq(IFMAsyncClient.RAIL_ACH));
        }

        @Test
        @DisplayName("returnCode=500 → ERROR, retry scheduled")
        void returnCodeOther() throws Exception {
            EHResult ehResult = ehResult(500, "Unexpected error", "stack trace...");
            FF_WS_evaluateACH_V13Response response = mockAchResponse(ehResult, null);
            when(ifmPort.fFWSEvaluateACHV13(any())).thenReturn(response);

            IFMResult result = asyncClient
                .evaluateACHAsync(new FF_WS_evaluateACH_V13Request())
                .get(5, TimeUnit.SECONDS);

            assertThat(result.getStatus()).isEqualTo(IFMResult.Status.ERROR);
            assertThat(result.getReturnCode()).isEqualTo(500);
            verify(retryService).schedule(any(), any(), eq(IFMAsyncClient.RAIL_ACH));
        }

        @Test
        @DisplayName("SOAP exception → SOAP_FAULT, retry scheduled")
        void soapException() throws Exception {
            when(ifmPort.fFWSEvaluateACHV13(any()))
                .thenThrow(new RuntimeException("Connection refused"));

            IFMResult result = asyncClient
                .evaluateACHAsync(new FF_WS_evaluateACH_V13Request())
                .get(5, TimeUnit.SECONDS);

            assertThat(result.getStatus()).isEqualTo(IFMResult.Status.SOAP_FAULT);
            verify(retryService).schedule(any(), any(), eq(IFMAsyncClient.RAIL_ACH));
        }
    }

    // ─── FedNow fail-safe ─────────────────────────────────────────────────────

    @Nested
    @DisplayName("FedNow fail-safe — all non-SUCCESS must not be success")
    class FedNowFailSafeTests {

        @Test
        @DisplayName("returnCode=0 → SUCCESS, no block signal")
        void fedNowSuccess() throws Exception {
            EHResult ehResult = ehResult(0, "Success", null);
            FF_WS_evaluateGeneric_V22Response response =
                mockGenericResponse(ehResult, new Object());
            when(ifmPort.fFWSEvaluateGenericV22(any())).thenReturn(response);

            IFMResult result = asyncClient
                .evaluateFedNowAsync(new FF_WS_evaluateGeneric_V22Request())
                .get(5, TimeUnit.SECONDS);

            assertThat(result.isSuccess()).isTrue();
            verify(retryService, never()).schedule(any(), any(), any());
        }

        @Test
        @DisplayName("returnCode=9 → non-SUCCESS (upstream BLOCKS), retry scheduled")
        void fedNowTimeout() throws Exception {
            EHResult ehResult = ehResult(9, "Timeout", null);
            FF_WS_evaluateGeneric_V22Response response =
                mockGenericResponse(ehResult, null);
            when(ifmPort.fFWSEvaluateGenericV22(any())).thenReturn(response);

            IFMResult result = asyncClient
                .evaluateFedNowAsync(new FF_WS_evaluateGeneric_V22Request())
                .get(5, TimeUnit.SECONDS);

            // Core assertion: upstream pipeline must BLOCK this transaction
            assertThat(result.isSuccess()).isFalse();
            assertThat(result.getStatus()).isEqualTo(IFMResult.Status.TIMEOUT_IN_AIS);
            // Retry must be scheduled (post-facto alert + profile update)
            verify(retryService).schedule(any(), eq(result), eq(IFMAsyncClient.RAIL_FEDNOW));
        }

        @Test
        @DisplayName("returnCode=10 → non-SUCCESS (upstream BLOCKS), retry scheduled")
        void fedNowTPE() throws Exception {
            EHResult ehResult = ehResult(10, "TPE", null);
            FF_WS_evaluateGeneric_V22Response response =
                mockGenericResponse(ehResult, null);
            when(ifmPort.fFWSEvaluateGenericV22(any())).thenReturn(response);

            IFMResult result = asyncClient
                .evaluateFedNowAsync(new FF_WS_evaluateGeneric_V22Request())
                .get(5, TimeUnit.SECONDS);

            assertThat(result.isSuccess()).isFalse();
            assertThat(result.getResendStrategy())
                .isEqualTo(IFMResult.ResendStrategy.WITH_FAILURE_IND_FALSE);
            verify(retryService).schedule(any(), eq(result), eq(IFMAsyncClient.RAIL_FEDNOW));
        }

        @Test
        @DisplayName("SOAP exception on FedNow → SOAP_FAULT, retry scheduled, upstream BLOCKS")
        void fedNowSoapFault() throws Exception {
            when(ifmPort.fFWSEvaluateGenericV22(any()))
                .thenThrow(new RuntimeException("AIS unreachable"));

            IFMResult result = asyncClient
                .evaluateFedNowAsync(new FF_WS_evaluateGeneric_V22Request())
                .get(5, TimeUnit.SECONDS);

            assertThat(result.isSuccess()).isFalse();
            assertThat(result.getStatus()).isEqualTo(IFMResult.Status.SOAP_FAULT);
            verify(retryService).schedule(any(), any(), eq(IFMAsyncClient.RAIL_FEDNOW));
        }
    }

    // ─── Retry scheduling safety ───────────────────────────────────────────────

    @Nested
    @DisplayName("Retry scheduling safety")
    class RetrySchedulingTests {

        @Test
        @DisplayName("retryService.schedule() throwing must not propagate to caller")
        void retrySchedulingFailureDoesNotPropagate() throws Exception {
            EHResult ehResult = ehResult(9, "Timeout", null);
            FF_WS_evaluateACH_V13Response response = mockAchResponse(ehResult, null);
            when(ifmPort.fFWSEvaluateACHV13(any())).thenReturn(response);

            // Retry service throws — must be swallowed
            doThrow(new RuntimeException("DB down"))
                .when(retryService).schedule(any(), any(), any());

            // Should NOT throw — caller must always get a result
            CompletableFuture<IFMResult> future = asyncClient
                .evaluateACHAsync(new FF_WS_evaluateACH_V13Request());

            assertThat(future).isNotNull();
            IFMResult result = future.get(5, TimeUnit.SECONDS);
            assertThat(result.getStatus()).isEqualTo(IFMResult.Status.TIMEOUT_IN_AIS);
        }
    }

    // ─── Test helpers ─────────────────────────────────────────────────────────

    private EHResult ehResult(int returnCode, String message, String additionalData) {
        EHResult r = mock(EHResult.class);                      // TODO: generated type
        when(r.getReturnCode()).thenReturn(returnCode);
        when(r.getMessage()).thenReturn(message);
        if (additionalData != null) {
            when(r.getAdditionalData()).thenReturn(additionalData);
        }
        return r;
    }

    private FF_WS_evaluateACH_V13Response mockAchResponse(EHResult ehResult, Object tupleOut) {
        FF_WS_evaluateACH_V13Response resp =             // TODO: generated type
            mock(FF_WS_evaluateACH_V13Response.class);
        when(resp.getFFWSEvaluateACHV13Return()).thenReturn(ehResult);
        when(resp.getAchOut()).thenReturn(tupleOut);
        return resp;
    }

    private FF_WS_evaluateGeneric_V22Response mockGenericResponse(EHResult ehResult,
                                                                    Object tupleOut) {
        FF_WS_evaluateGeneric_V22Response resp =         // TODO: generated type
            mock(FF_WS_evaluateGeneric_V22Response.class);
        when(resp.getFFWSEvaluateGenericV22Return()).thenReturn(ehResult);
        when(resp.getCustomOut()).thenReturn(tupleOut);
        return resp;
    }
}
