package com.example.actone.domain.event;

import com.example.actone.domain.PaymentRail;
import com.example.actone.domain.RiskTier;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;

/**
 * Inbound Kafka event published by the AIS layer after scoring a transaction.
 * Schema is owned by upstream — unknown fields are silently ignored.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record FraudAlertEvent(
        String alertId,
        String accountId,
        String transactionId,
        PaymentRail rail,
        BigDecimal amount,
        RiskTier riskTier,
        Instant evaluatedAt,
        Map<String, Object> metadata
) {}
