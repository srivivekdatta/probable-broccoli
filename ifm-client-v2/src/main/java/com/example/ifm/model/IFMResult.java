package com.example.ifm.model;

import lombok.Builder;
import lombok.Getter;
import lombok.ToString;

/**
 * Unified result wrapper for all IFM SOAP responses.
 *
 * Maps EHResult returnCodes (from IFM-X 10.3.0 Implementer Guide, p.13):
 *   0   → SUCCESS
 *   9   → TIMEOUT_IN_AIS          — AIS still processing, resend failureInd=true
 *   10  → THREAD_POOL_EXHAUSTED   — AIS dropped it,      resend failureInd=false
 *   other → ERROR                 — not processed,        resend failureInd=false
 *   (no response) → CLIENT_TIMEOUT — state unknown,       resend failureInd=true
 *
 * FedNow policy:
 *   Any non-SUCCESS → upstream BLOCKS the transaction.
 *   Retry is still scheduled for post-facto alert + profile update.
 */
@Getter
@Builder
@ToString
public class IFMResult {

    public enum Status {
        SUCCESS,
        TIMEOUT_IN_AIS,          // returnCode 9
        THREAD_POOL_EXHAUSTED,   // returnCode 10
        CLIENT_TIMEOUT,          // orTimeout() fired before IFM responded
        ERROR,                   // any other non-zero returnCode
        SOAP_FAULT               // CXF threw before reaching AIS
    }

    public enum ResendStrategy {
        WITH_FAILURE_IND_TRUE,   // IFM checks for duplicate before processing
        WITH_FAILURE_IND_FALSE,  // IFM skips duplicate check (not processed)
        NO_RESEND
    }

    private final Status status;
    private final ResendStrategy resendStrategy;
    private final String rail;

    // Populated on SUCCESS
    private final Object tupleOut;
    private final String responseCode;      // e.g. "Approve", "Decline"
    private final String transactionKey;
    private final boolean alertGenerated;
    private final double analyticsScore;

    // Populated on non-SUCCESS
    private final int returnCode;
    private final String message;
    private final String additionalData;

    // ─── Factory methods ─────────────────────────────────────────────────────

    public static IFMResult success(Object tupleOut,
                                     String responseCode,
                                     String transactionKey,
                                     boolean alertGenerated,
                                     double analyticsScore,
                                     String rail) {
        return IFMResult.builder()
                .status(Status.SUCCESS)
                .resendStrategy(ResendStrategy.NO_RESEND)
                .tupleOut(tupleOut)
                .responseCode(responseCode)
                .transactionKey(transactionKey)
                .alertGenerated(alertGenerated)
                .analyticsScore(analyticsScore)
                .rail(rail)
                .build();
    }

    public static IFMResult timeoutInAIS(String message, String rail) {
        return IFMResult.builder()
                .status(Status.TIMEOUT_IN_AIS)
                .resendStrategy(ResendStrategy.WITH_FAILURE_IND_TRUE)
                .returnCode(9)
                .message(message)
                .rail(rail)
                .build();
    }

    public static IFMResult threadPoolExhausted(String message, String rail) {
        return IFMResult.builder()
                .status(Status.THREAD_POOL_EXHAUSTED)
                .resendStrategy(ResendStrategy.WITH_FAILURE_IND_FALSE)
                .returnCode(10)
                .message(message)
                .rail(rail)
                .build();
    }

    public static IFMResult clientTimeout(String rail) {
        return IFMResult.builder()
                .status(Status.CLIENT_TIMEOUT)
                .resendStrategy(ResendStrategy.WITH_FAILURE_IND_TRUE)
                .returnCode(-1)
                .message("Client-side timeout — IFM state unknown")
                .rail(rail)
                .build();
    }

    public static IFMResult error(int returnCode,
                                   String message,
                                   String additionalData,
                                   String rail) {
        return IFMResult.builder()
                .status(Status.ERROR)
                .resendStrategy(ResendStrategy.WITH_FAILURE_IND_FALSE)
                .returnCode(returnCode)
                .message(message)
                .additionalData(additionalData)
                .rail(rail)
                .build();
    }

    public static IFMResult soapFault(String message, String rail) {
        return IFMResult.builder()
                .status(Status.SOAP_FAULT)
                .resendStrategy(ResendStrategy.NO_RESEND)
                .returnCode(-2)
                .message(message)
                .rail(rail)
                .build();
    }

    // ─── Convenience ─────────────────────────────────────────────────────────

    public boolean isSuccess() {
        return status == Status.SUCCESS;
    }

    /** Any non-SUCCESS that should be queued for offline retry. */
    public boolean requiresRetry() {
        return switch (status) {
            case TIMEOUT_IN_AIS,
                 THREAD_POOL_EXHAUSTED,
                 CLIENT_TIMEOUT,
                 ERROR -> true;
            default -> false;
        };
    }

    public boolean isApprove() {
        return isSuccess() && "Approve".equalsIgnoreCase(responseCode);
    }

    public boolean isDecline() {
        return isSuccess() && "Decline".equalsIgnoreCase(responseCode);
    }
}
