package com.example.actone.domain;

import java.time.Instant;

/**
 * Immutable audit log entry embedded within a FraudCase document.
 * Appended atomically via MongoDB $push — never updated after insertion.
 */
public record CaseEvent(
        CaseEventType type,
        CaseStatus fromStatus,
        CaseStatus toStatus,
        String actor,
        String detail,
        Instant occurredAt
) {

    public static CaseEvent of(CaseEventType type, CaseStatus from, CaseStatus to,
                               String actor, String detail) {
        return new CaseEvent(type, from, to, actor, detail, Instant.now());
    }
}
