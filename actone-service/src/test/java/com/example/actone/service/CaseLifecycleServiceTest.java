package com.example.actone.service;

import com.example.actone.domain.*;
import com.example.actone.domain.event.FraudAlertEvent;
import com.example.actone.kafka.CaseResolutionProducer;
import com.example.actone.metrics.CaseMetrics;
import com.example.actone.repository.CaseRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class CaseLifecycleServiceTest {

    @Mock private CaseRepository caseRepository;
    @Mock private MongoTemplate mongoTemplate;
    @Mock private CaseEnrichmentService enrichmentService;
    @Mock private CaseResolutionProducer resolutionProducer;
    @Mock private CaseMetrics metrics;

    private CaseLifecycleService service;

    @BeforeEach
    void setUp() {
        service = new CaseLifecycleService(
                caseRepository, mongoTemplate, enrichmentService, resolutionProducer, metrics);
    }

    @Test
    void createCaseFromAlert_givenNewAlert_savesCaseAndRecordsMetric() {
        var alert = buildAlert("alert-001", "acct-123");
        when(caseRepository.existsByAlertId("alert-001")).thenReturn(false);
        when(enrichmentService.enrich(alert)).thenReturn(Map.of("rail", "ACH"));
        when(caseRepository.save(any(FraudCase.class))).thenAnswer(inv -> {
            // simulate MongoDB assigning an ID
            var c = (FraudCase) inv.getArgument(0);
            return new FraudCase("case-abc", c.getAlertId(), c.getAccountId(),
                    c.getTransactionId(), c.getRail(), c.getAmount(), c.getRiskTier(),
                    c.getStatus(), c.getAssignedTo(), c.getAuditLog(), c.getNotes(),
                    c.getMetadata(), c.getCreatedAt(), c.getUpdatedAt());
        });

        service.createCaseFromAlert(alert);

        verify(caseRepository).save(any(FraudCase.class));
        verify(metrics).recordCaseCreated(RiskTier.HIGH, PaymentRail.ACH);
    }

    @Test
    void createCaseFromAlert_givenDuplicateAlert_skipsCreation() {
        var alert = buildAlert("alert-dup", "acct-123");
        when(caseRepository.existsByAlertId("alert-dup")).thenReturn(true);

        service.createCaseFromAlert(alert);

        verify(caseRepository, never()).save(any());
        verify(metrics, never()).recordCaseCreated(any(), any());
    }

    @Test
    void transitionStatus_givenValidTransition_updatesMongoAndPublishesOnTerminal() {
        var fraudCase = buildCase("case-001", CaseStatus.IN_REVIEW);
        when(caseRepository.findById("case-001"))
                .thenReturn(Optional.of(fraudCase))
                .thenReturn(Optional.of(buildCase("case-001", CaseStatus.CLOSED_FRAUD)));

        service.transitionStatus("case-001", CaseStatus.CLOSED_FRAUD, "investigator-1");

        verify(mongoTemplate).updateFirst(any(Query.class), any(Update.class), eq(FraudCase.class));
        verify(resolutionProducer).publish(argThat(e -> e.caseId().equals("case-001")
                && e.resolution() == CaseStatus.CLOSED_FRAUD));
        verify(metrics).recordStatusTransition(CaseStatus.IN_REVIEW, CaseStatus.CLOSED_FRAUD);
    }

    @Test
    void transitionStatus_givenInvalidTransition_throwsIllegalState() {
        var fraudCase = buildCase("case-002", CaseStatus.CLOSED_FRAUD);
        when(caseRepository.findById("case-002")).thenReturn(Optional.of(fraudCase));

        assertThatThrownBy(() -> service.transitionStatus("case-002", CaseStatus.IN_REVIEW, "actor"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("case-002");
    }

    @Test
    void transitionStatus_givenNonTerminalTransition_doesNotPublishEvent() {
        var fraudCase = buildCase("case-003", CaseStatus.OPEN);
        when(caseRepository.findById("case-003"))
                .thenReturn(Optional.of(fraudCase))
                .thenReturn(Optional.of(buildCase("case-003", CaseStatus.IN_REVIEW)));

        service.transitionStatus("case-003", CaseStatus.IN_REVIEW, "investigator-1");

        verify(resolutionProducer, never()).publish(any());
    }

    @Test
    void getCase_givenUnknownId_throwsCaseNotFoundException() {
        when(caseRepository.findById("unknown")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getCase("unknown"))
                .isInstanceOf(CaseLifecycleService.CaseNotFoundException.class);
    }

    @Test
    void addNote_givenValidCase_pushesNoteAndAuditEvent() {
        var fraudCase = buildCase("case-004", CaseStatus.IN_REVIEW);
        when(caseRepository.findById("case-004")).thenReturn(Optional.of(fraudCase));

        service.addNote("case-004", "investigator-1", "Suspicious velocity pattern detected");

        verify(mongoTemplate).updateFirst(any(Query.class), any(Update.class), eq(FraudCase.class));
    }

    // ── Builders ─────────────────────────────────────────────────────────────

    private FraudAlertEvent buildAlert(String alertId, String accountId) {
        return new FraudAlertEvent(alertId, accountId, "txn-001", PaymentRail.ACH,
                BigDecimal.valueOf(15000), RiskTier.HIGH, Instant.now(), Map.of());
    }

    private FraudCase buildCase(String caseId, CaseStatus status) {
        return new FraudCase(caseId, "alert-001", "acct-123", "txn-001",
                PaymentRail.ACH, BigDecimal.valueOf(15000), RiskTier.HIGH, status,
                null, List.of(), List.of(), Map.of(), Instant.now(), Instant.now());
    }
}
