package com.example.actone.repository;

import com.example.actone.domain.CaseStatus;
import com.example.actone.domain.FraudCase;
import com.example.actone.domain.RiskTier;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.mongodb.repository.MongoRepository;
import org.springframework.data.mongodb.repository.Query;

import java.time.Instant;
import java.util.Optional;

public interface CaseRepository extends MongoRepository<FraudCase, String> {

    Optional<FraudCase> findByAlertId(String alertId);

    boolean existsByAlertId(String alertId);

    Page<FraudCase> findByStatus(CaseStatus status, Pageable pageable);

    Page<FraudCase> findByAccountId(String accountId, Pageable pageable);

    Page<FraudCase> findByStatusAndRiskTier(CaseStatus status, RiskTier riskTier, Pageable pageable);

    Page<FraudCase> findByAssignedTo(String assignedTo, Pageable pageable);

    @Query("{ 'status': ?0, 'createdAt': { $lte: ?1 } }")
    Page<FraudCase> findStaleByStatus(CaseStatus status, Instant olderThan, Pageable pageable);
}
