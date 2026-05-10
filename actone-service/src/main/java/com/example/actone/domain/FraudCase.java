package com.example.actone.domain;

import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.PersistenceCreator;
import org.springframework.data.mongodb.core.mapping.Document;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Root MongoDB document for a fraud investigation case.
 *
 * ID is assigned by MongoDB on first save — callers must pass null for caseId
 * when creating new cases via {@link #createNew}.
 */
@Document(collection = "cases")
public final class FraudCase {

    @Id
    private final String caseId;
    private final String alertId;
    private final String accountId;
    private final String transactionId;
    private final PaymentRail rail;
    private final BigDecimal amount;
    private final RiskTier riskTier;
    private final CaseStatus status;
    private final String assignedTo;
    private final List<CaseEvent> auditLog;
    private final List<InvestigatorNote> notes;
    private final Map<String, Object> metadata;
    private final Instant createdAt;
    private final Instant updatedAt;

    @PersistenceCreator
    public FraudCase(String caseId, String alertId, String accountId, String transactionId,
                     PaymentRail rail, BigDecimal amount, RiskTier riskTier, CaseStatus status,
                     String assignedTo, List<CaseEvent> auditLog, List<InvestigatorNote> notes,
                     Map<String, Object> metadata, Instant createdAt, Instant updatedAt) {
        this.caseId = caseId;
        this.alertId = alertId;
        this.accountId = accountId;
        this.transactionId = transactionId;
        this.rail = rail;
        this.amount = amount;
        this.riskTier = riskTier;
        this.status = status;
        this.assignedTo = assignedTo;
        this.auditLog = auditLog != null ? Collections.unmodifiableList(auditLog) : List.of();
        this.notes = notes != null ? Collections.unmodifiableList(notes) : List.of();
        this.metadata = metadata != null ? Collections.unmodifiableMap(metadata) : Map.of();
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
    }

    public static FraudCase createNew(String alertId, String accountId, String transactionId,
                                      PaymentRail rail, BigDecimal amount, RiskTier riskTier,
                                      Map<String, Object> metadata) {
        var now = Instant.now();
        var creationEvent = CaseEvent.of(CaseEventType.CASE_CREATED, null, CaseStatus.OPEN,
                "system", "Case created from alert " + alertId);
        return new FraudCase(null, alertId, accountId, transactionId, rail, amount, riskTier,
                CaseStatus.OPEN, null, List.of(creationEvent), List.of(), metadata, now, now);
    }

    public String getCaseId()              { return caseId; }
    public String getAlertId()             { return alertId; }
    public String getAccountId()           { return accountId; }
    public String getTransactionId()       { return transactionId; }
    public PaymentRail getRail()           { return rail; }
    public BigDecimal getAmount()          { return amount; }
    public RiskTier getRiskTier()          { return riskTier; }
    public CaseStatus getStatus()          { return status; }
    public String getAssignedTo()          { return assignedTo; }
    public List<CaseEvent> getAuditLog()   { return auditLog; }
    public List<InvestigatorNote> getNotes() { return notes; }
    public Map<String, Object> getMetadata() { return metadata; }
    public Instant getCreatedAt()          { return createdAt; }
    public Instant getUpdatedAt()          { return updatedAt; }
}
