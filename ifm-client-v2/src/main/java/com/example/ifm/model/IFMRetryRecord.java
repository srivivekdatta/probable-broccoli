package com.example.ifm.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;

/**
 * Retry queue record for failed IFM requests.
 *
 * resendDueToFailureInd rules (IFM-X 10.3.0 Implementer Guide, p.13):
 *   true  → AIS may have already processed — IFM will dedup before reprocessing
 *            Use for: TIMEOUT_IN_AIS, CLIENT_TIMEOUT
 *   false → AIS definitely did NOT process — skip dedup check for speed
 *            Use for: THREAD_POOL_EXHAUSTED, ERROR, SOAP_FAULT
 *
 * Production storage: replace the in-memory list in IFMRetryService with:
 *   - JPA entity + repository (recommended for WF environment)
 *   - Redis sorted set (score = retryAfter epoch millis)
 *   - Kafka topic with delayed consumer group
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class IFMRetryRecord {

    public enum RetryStatus {
        PENDING,
        IN_PROGRESS,
        SUCCEEDED,
        FAILED_PERMANENTLY
    }

    private String id;
    private String rail;                        // ACH / WIRE / FEDNOW

    // Serialized request for replay
    private String serializedRequest;
    private String requestClassName;            // For deserialization

    // IFM resend behavior
    private boolean resendDueToFailureInd;

    // Original failure context
    private IFMResult.Status originalFailureStatus;
    private int originalReturnCode;
    private String originalMessage;

    // Scheduling
    private Instant createdAt;
    private Instant retryAfter;                 // Min 2 hours from createdAt
    private Instant lastAttemptAt;
    private int attemptCount;
    private RetryStatus retryStatus;

    // Correlation
    private String transactionId;
    private String channelRef;
}
