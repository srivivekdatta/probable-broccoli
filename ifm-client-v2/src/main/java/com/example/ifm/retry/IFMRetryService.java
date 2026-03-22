package com.example.ifm.retry;

import com.example.ifm.model.IFMResult;
import com.example.ifm.model.IFMRetryRecord;
import com.example.ifm.model.IFMRetryRecord.RetryStatus;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Offline retry queue for failed IFM requests.
 *
 * Retry rules (IFM-X 10.3.0 Implementer Guide, p.13-14):
 * ─────────────────────────────────────────────────────────────────────────────
 * 1. NEVER retry immediately — minimum 2 hours delay.
 * 2. resendDueToFailureInd=true  → for TIMEOUT_IN_AIS, CLIENT_TIMEOUT
 *      IFM checks if it already processed this request before reprocessing.
 * 3. resendDueToFailureInd=false → for THREAD_POOL_EXHAUSTED, ERROR, SOAP_FAULT
 *      IFM skips the duplicate check (safe — it definitely never processed it).
 * 4. Limit concurrent retries — don't re-trigger AIS thread pool exhaustion.
 * 5. Process during off-peak hours where possible.
 *
 * Goals of retrying even for FedNow (from IFM docs):
 *   - If fraudulent: generate post-facto alert, take offline action to limit losses
 *   - IFM profiles are updated → improves future risk scoring accuracy
 *
 * ─── Production TODO ─────────────────────────────────────────────────────────
 * Replace the in-memory CopyOnWriteArrayList with a persistent store:
 *
 *   Option 1 — JPA (recommended for WF):
 *     @Entity IFMRetryRecordEntity + IFMRetryRecordRepository
 *     Replace retryQueue.add() → repository.save()
 *     Replace retryQueue.stream() → repository.findDueRetries(Instant.now(), MAX_ATTEMPTS)
 *
 *   Option 2 — Redis sorted set:
 *     Score = retryAfter.toEpochMilli()
 *     ZRANGEBYSCORE key 0 <now_epoch> LIMIT 0 10
 *
 *   Option 3 — Kafka delayed topic:
 *     Produce to retry topic, consumer group processes after delay
 * ─────────────────────────────────────────────────────────────────────────────
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class IFMRetryService {

    private final ObjectMapper objectMapper;

    // TODO: Replace with persistent store (see class Javadoc above)
    private final CopyOnWriteArrayList<IFMRetryRecord> retryQueue =
        new CopyOnWriteArrayList<>();

    private static final int MIN_RETRY_DELAY_HOURS = 2;
    private static final int MAX_CONCURRENT_RETRIES = 10;
    private static final int MAX_ATTEMPTS = 3;

    /**
     * Schedule a failed IFM request for offline retry.
     * Called from IFMAsyncClient on any non-SUCCESS result.
     */
    public void schedule(Object originalRequest, IFMResult failedResult, String rail) {

        boolean resendDueToFailureInd = switch (failedResult.getStatus()) {
            // AIS may have processed — use dedup check on resend
            case TIMEOUT_IN_AIS, CLIENT_TIMEOUT -> true;
            // AIS definitely did NOT process — skip dedup for speed
            case THREAD_POOL_EXHAUSTED, ERROR, SOAP_FAULT -> false;
            default -> false;
        };

        String serialized;
        try {
            serialized = objectMapper.writeValueAsString(originalRequest);
        } catch (Exception ex) {
            log.error("[{}] Cannot serialize request for retry queue — record lost: {}",
                    rail, ex.getMessage());
            return;
        }

        IFMRetryRecord record = IFMRetryRecord.builder()
            .id(UUID.randomUUID().toString())
            .rail(rail)
            .serializedRequest(serialized)
            .requestClassName(originalRequest.getClass().getName())
            .resendDueToFailureInd(resendDueToFailureInd)
            .originalFailureStatus(failedResult.getStatus())
            .originalReturnCode(failedResult.getReturnCode())
            .originalMessage(failedResult.getMessage())
            .createdAt(Instant.now())
            .retryAfter(Instant.now().plus(MIN_RETRY_DELAY_HOURS, ChronoUnit.HOURS))
            .attemptCount(0)
            .retryStatus(RetryStatus.PENDING)
            .build();

        // TODO: retryRepository.save(record);
        retryQueue.add(record);

        log.info("[{}] Retry queued → id={} resendFailureInd={} retryAfter={} " +
                 "originalStatus={} returnCode={}",
                rail, record.getId(), resendDueToFailureInd, record.getRetryAfter(),
                failedResult.getStatus(), failedResult.getReturnCode());
    }

    /**
     * Off-peak batch retry processor.
     * Cron configured via ifm.retry.cron (default: 2 AM daily).
     * Adjust to your team's off-peak window.
     */
    @Scheduled(cron = "${ifm.retry.cron:0 0 2 * * *}")
    public void processRetryQueue() {
        log.info("IFM retry queue processing started");

        // TODO: Replace with: retryRepository.findDueRetries(Instant.now(), MAX_ATTEMPTS)
        List<IFMRetryRecord> dueRecords = retryQueue.stream()
            .filter(r -> r.getRetryStatus() == RetryStatus.PENDING)
            .filter(r -> r.getRetryAfter().isBefore(Instant.now()))
            .filter(r -> r.getAttemptCount() < MAX_ATTEMPTS)
            .limit(MAX_CONCURRENT_RETRIES)
            .toList();

        log.info("Found {} records due for retry", dueRecords.size());
        dueRecords.forEach(this::processRecord);
    }

    private void processRecord(IFMRetryRecord record) {
        log.info("[{}] Retrying → id={} attempt={}/{} resendFailureInd={}",
                record.getRail(), record.getId(),
                record.getAttemptCount() + 1, MAX_ATTEMPTS,
                record.isResendDueToFailureInd());

        record.setRetryStatus(RetryStatus.IN_PROGRESS);
        record.setLastAttemptAt(Instant.now());
        record.setAttemptCount(record.getAttemptCount() + 1);

        try {
            Class<?> reqClass = Class.forName(record.getRequestClassName());
            Object request = objectMapper.readValue(record.getSerializedRequest(), reqClass);

            // Set resendDueToFailureInd on the inner TupleType of the request.
            // TODO: Replace with actual generated type routing:
            //
            //   switch (record.getRail()) {
            //     case "ACH" -> {
            //       FF_WS_evaluateACH_V13Request r = (FF_WS_evaluateACH_V13Request) request;
            //       r.getAch().setResendDueToFailureInd(record.isResendDueToFailureInd());
            //       EHResult result = ifmPort.fFWSEvaluateACHV13(r)
            //                               .getFFWSEvaluateACHV13Return();
            //       handleRetryResult(result, record);
            //     }
            //     case "WIRE" -> { ... }
            //     case "FEDNOW" -> { ... }
            //   }
            //
            resubmitToIFM(request, record);

            record.setRetryStatus(RetryStatus.SUCCEEDED);
            log.info("[{}] Retry succeeded → id={}", record.getRail(), record.getId());

        } catch (Exception ex) {
            log.error("[{}] Retry failed → id={} attempt={} error: {}",
                    record.getRail(), record.getId(), record.getAttemptCount(), ex.getMessage(), ex);

            if (record.getAttemptCount() >= MAX_ATTEMPTS) {
                record.setRetryStatus(RetryStatus.FAILED_PERMANENTLY);
                log.error("[{}] Permanently failed after {} attempts → id={}. " +
                          "Manual review required.",
                          record.getRail(), MAX_ATTEMPTS, record.getId());
                // TODO: Alert fraud ops (PagerDuty / JIRA ticket / email)
            } else {
                // Exponential back-off: 2h, 4h, 6h
                record.setRetryStatus(RetryStatus.PENDING);
                record.setRetryAfter(Instant.now().plus(
                    (long) MIN_RETRY_DELAY_HOURS * record.getAttemptCount(),
                    ChronoUnit.HOURS));
            }
        }

        // TODO: retryRepository.save(record);
    }

    private void resubmitToIFM(Object request, IFMRetryRecord record) {
        // TODO: Wire up actual port calls — see processRecord() comment above
        log.info("[{}] Resubmitting to IFM → id={} resendFailureInd={}",
                record.getRail(), record.getId(), record.isResendDueToFailureInd());
    }
}
