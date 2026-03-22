package com.example.ifm.handler;

import com.example.ifm.metrics.IFMMetricsRecorder;
import com.example.ifm.model.IFMResult;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * Translates EHResult returnCodes → IFMResult.
 *
 * EHResult is only relevant for SOAP-based web services (not REST).
 * Source: IFM-X 10.3.0 Implementer Guide, "EHResult" section.
 *
 * ─── Wiring up generated types ───────────────────────────────────────────────
 * After wsdl2java generates stubs, replace Object tupleOut with the actual
 * method-specific type in each handle() call from IFMAsyncClient.
 *
 * The EHResult type itself is generated — import from:
 *   com.example.ifm.generated.EHResult
 *
 * TupleOut types follow the naming pattern:
 *   FF_WS_evaluate<MethodName>_<name>Out_TupleType
 * Examples:
 *   FF_WS_evaluateACH_V13_AchOut_TupleType
 *   FF_WS_evaluateWire_V14_WireOut_TupleType
 *   FF_WS_evaluateGeneric_V22_CustomOut_TupleType  ← used for FedNow
 *
 * See IFMResponseHandler.extractResponseCode() for how to pull actionResultsSet.
 * ─────────────────────────────────────────────────────────────────────────────
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class IFMResponseHandler {

    private final IFMMetricsRecorder metrics;

    /**
     * @param ehResult  Generated EHResult from SOAP response
     * @param tupleOut  Method-specific output tuple (cast to your generated type)
     * @param rail      ACH / WIRE / FEDNOW
     */
    public IFMResult handle(EHResult ehResult, Object tupleOut, String rail) {

        if (ehResult == null) {
            log.error("[{}] Null EHResult — malformed IFM response", rail);
            metrics.recordError(rail, "null_ehresult");
            return IFMResult.error(-99, "Null EHResult", null, rail);
        }

        int code = ehResult.getReturnCode();

        return switch (code) {

            case 0 -> handleSuccess(ehResult, tupleOut, rail);

            case 9 -> {
                // AIS is still processing this request.
                // resendDueToFailureInd=true on retry — IFM will dedup.
                log.warn("[{}] Timeout in AIS (returnCode=9) — AIS still processing. " +
                         "message={}", rail, ehResult.getMessage());
                metrics.recordReturnCode(rail, 9);
                yield IFMResult.timeoutInAIS(ehResult.getMessage(), rail);
            }

            case 10 -> {
                // AIS dropped the request — thread pool was full.
                // resendDueToFailureInd=false on retry — safe, no dedup needed.
                log.warn("[{}] Thread Pool Exhausted (returnCode=10) — AIS dropped request. " +
                         "message={}", rail, ehResult.getMessage());
                metrics.recordReturnCode(rail, 10);
                yield IFMResult.threadPoolExhausted(ehResult.getMessage(), rail);
            }

            default -> {
                log.error("[{}] IFM error returnCode={} message={} additionalData={}",
                        rail, code, ehResult.getMessage(), ehResult.getAdditionalData());
                metrics.recordReturnCode(rail, code);
                yield IFMResult.error(
                        code,
                        ehResult.getMessage(),
                        ehResult.getAdditionalData(),
                        rail);
            }
        };
    }

    private IFMResult handleSuccess(EHResult ehResult, Object tupleOut, String rail) {

        // ── Replace with actual generated type casts ──────────────────────────
        // Pattern for all flat methods (ACH, Wire, P2P, Login, etc.):
        //
        //   FF_WS_evaluateACH_V13_AchOut_TupleType t =
        //       (FF_WS_evaluateACH_V13_AchOut_TupleType) tupleOut;
        //
        //   String responseCode = t.getActionResultsSet()
        //       .getActionResultsSet_InnerSet()
        //       .stream()
        //       .filter(a -> "responseCode".equalsIgnoreCase(a.getName()))
        //       .map(FF_WS_evaluateACH_V13_ActionResultsSet_InnerSet_TupleType::getValue)
        //       .findFirst()
        //       .orElse("Unknown");
        //
        //   String transactionKey   = t.getTransactionKey();
        //   boolean alertGenerated  = t.isIsAlertGenerated();
        //   double analyticsScore   = t.getActimizeAnalyticsScore().doubleValue();
        //
        // ─────────────────────────────────────────────────────────────────────

        String responseCode    = extractResponseCode(tupleOut);
        String transactionKey  = extractTransactionKey(tupleOut);
        boolean alertGenerated = extractAlertGenerated(tupleOut);
        double analyticsScore  = extractAnalyticsScore(tupleOut);

        log.info("[{}] SUCCESS → txnKey={} responseCode={} score={} alert={}",
                rail, transactionKey, responseCode, analyticsScore, alertGenerated);

        metrics.recordSuccess(rail, responseCode, analyticsScore);

        return IFMResult.success(
                tupleOut, responseCode, transactionKey,
                alertGenerated, analyticsScore, rail);
    }

    // ─── Placeholder extractors — replace with generated type casts ───────────

    private String extractResponseCode(Object tupleOut) {
        // See comment in handleSuccess() above for the real implementation.
        // The responseCode lives in actionResultsSet.actionResultsSet_InnerSet
        // as a name/value pair where name="responseCode".
        return "Unknown"; // placeholder
    }

    private String extractTransactionKey(Object tupleOut) {
        // return ((YourTupleType) tupleOut).getTransactionKey();
        return "Unknown"; // placeholder
    }

    private boolean extractAlertGenerated(Object tupleOut) {
        // return ((YourTupleType) tupleOut).isIsAlertGenerated();
        return false; // placeholder
    }

    private double extractAnalyticsScore(Object tupleOut) {
        // return ((YourTupleType) tupleOut).getActimizeAnalyticsScore().doubleValue();
        return 0.0; // placeholder
    }
}
