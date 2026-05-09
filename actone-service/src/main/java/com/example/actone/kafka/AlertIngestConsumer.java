package com.example.actone.kafka;

import com.example.actone.domain.event.FraudAlertEvent;
import com.example.actone.service.CaseLifecycleService;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

@Component
public class AlertIngestConsumer {

    private static final Logger log = LoggerFactory.getLogger(AlertIngestConsumer.class);
    private static final long BATCH_TIMEOUT_MS = 10_000L;

    private final CaseLifecycleService caseLifecycleService;
    private final ExecutorService executor;

    public AlertIngestConsumer(CaseLifecycleService caseLifecycleService) {
        this.caseLifecycleService = caseLifecycleService;
        // sized for burst: 3 partitions × 2 = 6 threads
        this.executor = Executors.newFixedThreadPool(6,
                Thread.ofPlatform().name("alert-ingest-", 0).factory());
    }

    @KafkaListener(
            topics = "${actone.kafka.alerts-topic}",
            containerFactory = "alertListenerContainerFactory"
    )
    public void consume(List<ConsumerRecord<String, FraudAlertEvent>> records, Acknowledgment ack) {
        log.info("Received alert batch size={}", records.size());

        var futures = records.stream()
                .map(record -> CompletableFuture.runAsync(() -> processRecord(record), executor))
                .toList();

        CompletableFuture.allOf(futures.toArray(new CompletableFuture[0]))
                .orTimeout(BATCH_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .whenComplete((v, ex) -> {
                    if (ex == null) {
                        ack.acknowledge();
                        log.debug("Batch acknowledged, size={}", records.size());
                    } else {
                        log.error("Batch processing failed, will not acknowledge for retry", ex);
                    }
                });
    }

    private void processRecord(ConsumerRecord<String, FraudAlertEvent> record) {
        var event = record.value();
        try (var ignored = MDC.putCloseable("alertId", event.alertId());
             var ignored2 = MDC.putCloseable("accountId", maskAccount(event.accountId()))) {
            caseLifecycleService.createCaseFromAlert(event);
        } catch (Exception ex) {
            log.error("Failed to process alert alertId={} partition={} offset={}",
                    event.alertId(), record.partition(), record.offset(), ex);
            throw ex;
        }
    }

    private String maskAccount(String accountId) {
        if (accountId == null || accountId.length() < 4) return "****";
        return "*".repeat(accountId.length() - 4) + accountId.substring(accountId.length() - 4);
    }
}
