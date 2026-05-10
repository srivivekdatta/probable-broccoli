package com.example.actone.service;

import com.example.actone.config.ActOneProperties;
import com.example.actone.domain.event.FraudAlertEvent;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import io.github.resilience4j.retry.annotation.Retry;
import io.github.resilience4j.timelimiter.annotation.TimeLimiter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.util.HashMap;
import java.util.Map;

/**
 * Enriches a fraud alert with additional context from IDB before case creation.
 * Falls back to minimal metadata on IDB degradation to avoid blocking ingest.
 */
@Service
public class CaseEnrichmentService {

    private static final Logger log = LoggerFactory.getLogger(CaseEnrichmentService.class);

    private final RestClient restClient;

    public CaseEnrichmentService(ActOneProperties properties) {
        this.restClient = RestClient.builder()
                .baseUrl(properties.enrichment().idbBaseUrl())
                .build();
    }

    @CircuitBreaker(name = "idb-enrichment", fallbackMethod = "enrichFallback")
    @TimeLimiter(name = "idb-enrichment")
    @Retry(name = "idb-enrichment")
    public Map<String, Object> enrich(FraudAlertEvent alert) {
        // TODO: replace with actual IDB REST call when IDB API is available
        // GET /api/v1/accounts/{accountId}/profile
        log.debug("Enriching alert alertId={} from IDB", alert.alertId());

        var enriched = new HashMap<String, Object>();
        enriched.put("rail", alert.rail() != null ? alert.rail().name() : "UNKNOWN");
        enriched.put("evaluatedAt", alert.evaluatedAt() != null ? alert.evaluatedAt().toString() : null);
        if (alert.metadata() != null) {
            enriched.putAll(alert.metadata());
        }
        return enriched;
    }

    @SuppressWarnings("unused")
    private Map<String, Object> enrichFallback(FraudAlertEvent alert, Exception ex) {
        log.warn("IDB enrichment unavailable for alertId={}, using minimal metadata: {}",
                alert.alertId(), ex.getMessage());
        return alert.metadata() != null ? new HashMap<>(alert.metadata()) : new HashMap<>();
    }
}
