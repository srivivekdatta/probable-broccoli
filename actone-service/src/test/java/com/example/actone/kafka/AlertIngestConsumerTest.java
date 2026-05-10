package com.example.actone.kafka;

import com.example.actone.domain.PaymentRail;
import com.example.actone.domain.RiskTier;
import com.example.actone.domain.event.FraudAlertEvent;
import com.example.actone.service.CaseLifecycleService;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.support.Acknowledgment;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AlertIngestConsumerTest {

    @Mock private CaseLifecycleService caseLifecycleService;
    @Mock private Acknowledgment acknowledgment;

    private AlertIngestConsumer consumer;

    @BeforeEach
    void setUp() {
        consumer = new AlertIngestConsumer(caseLifecycleService);
    }

    @Test
    void consume_givenValidBatch_processesAllAndAcknowledges() {
        var records = List.of(
                buildRecord("alert-001", "acct-001"),
                buildRecord("alert-002", "acct-002")
        );

        consumer.consume(records, acknowledgment);

        await().atMost(3, TimeUnit.SECONDS).untilAsserted(() -> {
            verify(caseLifecycleService, times(2)).createCaseFromAlert(any());
            verify(acknowledgment).acknowledge();
        });
    }

    @Test
    void consume_givenPoisonPill_doesNotAcknowledgeBatch() {
        doThrow(new IllegalArgumentException("bad payload"))
                .when(caseLifecycleService).createCaseFromAlert(any());

        var records = List.of(buildRecord("bad-alert", "acct-001"));

        consumer.consume(records, acknowledgment);

        await().atMost(3, TimeUnit.SECONDS).untilAsserted(() ->
                verify(acknowledgment, never()).acknowledge());
    }

    private ConsumerRecord<String, FraudAlertEvent> buildRecord(String alertId, String accountId) {
        var event = new FraudAlertEvent(alertId, accountId, "txn-001", PaymentRail.ACH,
                BigDecimal.valueOf(5000), RiskTier.MEDIUM, Instant.now(), Map.of());
        return new ConsumerRecord<>("fraud.alerts.created", 0, 0L, accountId, event);
    }
}
