package com.example.actone.web.dto;

import com.example.actone.domain.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;

public record CaseResponse(
        String caseId,
        String alertId,
        String accountId,
        String transactionId,
        PaymentRail rail,
        BigDecimal amount,
        RiskTier riskTier,
        CaseStatus status,
        String assignedTo,
        List<CaseEvent> auditLog,
        List<InvestigatorNote> notes,
        Map<String, Object> metadata,
        Instant createdAt,
        Instant updatedAt
) {

    public static CaseResponse from(FraudCase fraudCase) {
        return new CaseResponse(
                fraudCase.getCaseId(),
                fraudCase.getAlertId(),
                fraudCase.getAccountId(),
                fraudCase.getTransactionId(),
                fraudCase.getRail(),
                fraudCase.getAmount(),
                fraudCase.getRiskTier(),
                fraudCase.getStatus(),
                fraudCase.getAssignedTo(),
                fraudCase.getAuditLog(),
                fraudCase.getNotes(),
                fraudCase.getMetadata(),
                fraudCase.getCreatedAt(),
                fraudCase.getUpdatedAt()
        );
    }
}
