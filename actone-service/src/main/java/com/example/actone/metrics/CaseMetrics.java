package com.example.actone.metrics;

import com.example.actone.domain.CaseStatus;
import com.example.actone.domain.PaymentRail;
import com.example.actone.domain.RiskTier;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

@Component
public class CaseMetrics {

    private static final String CASES_CREATED    = "actone.cases.created";
    private static final String STATUS_TRANSITION = "actone.cases.transition";

    private final MeterRegistry registry;

    public CaseMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    public void recordCaseCreated(RiskTier riskTier, PaymentRail rail) {
        Counter.builder(CASES_CREATED)
                .tag("riskTier", riskTier != null ? riskTier.name() : "UNKNOWN")
                .tag("rail", rail != null ? rail.name() : "UNKNOWN")
                .description("Total fraud cases created")
                .register(registry)
                .increment();
    }

    public void recordStatusTransition(CaseStatus from, CaseStatus to) {
        Counter.builder(STATUS_TRANSITION)
                .tag("from", from.name())
                .tag("to", to.name())
                .description("Case status transitions")
                .register(registry)
                .increment();
    }
}
