package com.example.actone.domain.event;

import com.example.actone.domain.CaseStatus;
import com.example.actone.domain.RiskTier;

import java.time.Instant;

/**
 * Outbound Kafka event published when a case reaches a terminal status.
 * Consumed by SAR filing, reporting, and analytics pipelines.
 */
public record CaseResolvedEvent(
        String caseId,
        String alertId,
        String accountId,
        CaseStatus resolution,
        RiskTier riskTier,
        String resolvedBy,
        Instant resolvedAt
) {}
