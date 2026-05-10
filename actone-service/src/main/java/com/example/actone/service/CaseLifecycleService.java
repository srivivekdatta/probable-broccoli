package com.example.actone.service;

import com.example.actone.domain.*;
import com.example.actone.domain.event.CaseResolvedEvent;
import com.example.actone.domain.event.FraudAlertEvent;
import com.example.actone.kafka.CaseResolutionProducer;
import com.example.actone.metrics.CaseMetrics;
import com.example.actone.repository.CaseRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.lang.NonNull;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

@Service
public class CaseLifecycleService {

    private static final Logger log = LoggerFactory.getLogger(CaseLifecycleService.class);

    private static final Map<CaseStatus, Set<CaseStatus>> VALID_TRANSITIONS = Map.of(
            CaseStatus.OPEN,         EnumSet.of(CaseStatus.IN_REVIEW),
            CaseStatus.IN_REVIEW,    EnumSet.of(CaseStatus.ESCALATED, CaseStatus.CLOSED_FRAUD, CaseStatus.CLOSED_NON_FRAUD),
            CaseStatus.ESCALATED,    EnumSet.of(CaseStatus.CLOSED_FRAUD, CaseStatus.CLOSED_NON_FRAUD),
            CaseStatus.CLOSED_FRAUD,     EnumSet.noneOf(CaseStatus.class),
            CaseStatus.CLOSED_NON_FRAUD, EnumSet.noneOf(CaseStatus.class)
    );

    private static final Set<CaseStatus> TERMINAL_STATUSES =
            EnumSet.of(CaseStatus.CLOSED_FRAUD, CaseStatus.CLOSED_NON_FRAUD);

    private final CaseRepository caseRepository;
    private final MongoTemplate mongoTemplate;
    private final CaseEnrichmentService enrichmentService;
    private final CaseResolutionProducer resolutionProducer;
    private final CaseMetrics metrics;

    public CaseLifecycleService(CaseRepository caseRepository, MongoTemplate mongoTemplate,
                                CaseEnrichmentService enrichmentService,
                                CaseResolutionProducer resolutionProducer,
                                CaseMetrics metrics) {
        this.caseRepository = caseRepository;
        this.mongoTemplate = mongoTemplate;
        this.enrichmentService = enrichmentService;
        this.resolutionProducer = resolutionProducer;
        this.metrics = metrics;
    }

    public void createCaseFromAlert(@NonNull FraudAlertEvent alert) {
        if (caseRepository.existsByAlertId(alert.alertId())) {
            log.warn("Case already exists for alertId={}, skipping duplicate", alert.alertId());
            return;
        }

        var metadata = enrichmentService.enrich(alert);
        var fraudCase = FraudCase.createNew(
                alert.alertId(), alert.accountId(), alert.transactionId(),
                alert.rail(), alert.amount(), alert.riskTier(), metadata);

        var saved = caseRepository.save(fraudCase);

        try (var ignored = MDC.putCloseable("caseId", saved.getCaseId())) {
            log.info("Case created caseId={} alertId={} riskTier={}",
                    saved.getCaseId(), alert.alertId(), alert.riskTier());
            metrics.recordCaseCreated(alert.riskTier(), alert.rail());
        }
    }

    @Transactional(readOnly = true)
    public Page<FraudCase> listByStatus(@NonNull CaseStatus status, Pageable pageable) {
        return caseRepository.findByStatus(status, pageable);
    }

    @Transactional(readOnly = true)
    public FraudCase getCase(@NonNull String caseId) {
        return caseRepository.findById(caseId)
                .orElseThrow(() -> new CaseNotFoundException(caseId));
    }

    public FraudCase transitionStatus(@NonNull String caseId, @NonNull CaseStatus newStatus,
                                      @NonNull String actor) {
        var current = getCase(caseId);
        validateTransition(current.getStatus(), newStatus, caseId);

        var event = CaseEvent.of(CaseEventType.STATUS_CHANGED, current.getStatus(), newStatus,
                actor, "Status changed to " + newStatus);

        mongoTemplate.updateFirst(
                Query.query(Criteria.where("_id").is(caseId)),
                new Update()
                        .set("status", newStatus)
                        .set("updatedAt", Instant.now())
                        .push("auditLog", event),
                FraudCase.class
        );

        log.info("Case status transition caseId={} from={} to={} actor={}",
                caseId, current.getStatus(), newStatus, actor);
        metrics.recordStatusTransition(current.getStatus(), newStatus);

        var updated = getCase(caseId);
        if (TERMINAL_STATUSES.contains(newStatus)) {
            publishResolution(updated, actor);
        }
        return updated;
    }

    public FraudCase addNote(@NonNull String caseId, @NonNull String author,
                             @NonNull String content) {
        // verify case exists before writing
        getCase(caseId);

        var note = InvestigatorNote.of(author, content);
        var event = CaseEvent.of(CaseEventType.NOTE_ADDED, null, null, author, "Note added");

        mongoTemplate.updateFirst(
                Query.query(Criteria.where("_id").is(caseId)),
                new Update()
                        .set("updatedAt", Instant.now())
                        .push("notes", note)
                        .push("auditLog", event),
                FraudCase.class
        );

        log.debug("Note added caseId={} author={}", caseId, author);
        return getCase(caseId);
    }

    public FraudCase assignCase(@NonNull String caseId, @NonNull String assignee,
                                @NonNull String actor) {
        getCase(caseId);

        var event = CaseEvent.of(CaseEventType.ASSIGNED, null, null, actor,
                "Assigned to " + assignee);

        mongoTemplate.updateFirst(
                Query.query(Criteria.where("_id").is(caseId)),
                new Update()
                        .set("assignedTo", assignee)
                        .set("updatedAt", Instant.now())
                        .push("auditLog", event),
                FraudCase.class
        );

        log.info("Case assigned caseId={} assignee={} actor={}", caseId, assignee, actor);
        return getCase(caseId);
    }

    private void validateTransition(CaseStatus current, CaseStatus next, String caseId) {
        var allowed = VALID_TRANSITIONS.getOrDefault(current, Set.of());
        if (!allowed.contains(next)) {
            throw new IllegalStateException(
                    "Invalid transition for caseId=%s: %s → %s".formatted(caseId, current, next));
        }
    }

    private void publishResolution(FraudCase fraudCase, String resolvedBy) {
        var event = new CaseResolvedEvent(
                fraudCase.getCaseId(), fraudCase.getAlertId(), fraudCase.getAccountId(),
                fraudCase.getStatus(), fraudCase.getRiskTier(), resolvedBy, Instant.now());
        resolutionProducer.publish(event);
    }

    public static final class CaseNotFoundException extends RuntimeException {
        public CaseNotFoundException(String caseId) {
            super("Case not found: " + caseId);
        }
    }
}
