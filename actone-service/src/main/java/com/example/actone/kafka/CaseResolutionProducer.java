package com.example.actone.kafka;

import com.example.actone.config.ActOneProperties;
import com.example.actone.domain.event.CaseResolvedEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

@Component
public class CaseResolutionProducer {

    private static final Logger log = LoggerFactory.getLogger(CaseResolutionProducer.class);

    private final KafkaTemplate<String, Object> kafkaTemplate;
    private final String resolvedTopic;

    public CaseResolutionProducer(KafkaTemplate<String, Object> kafkaTemplate,
                                  ActOneProperties properties) {
        this.kafkaTemplate = kafkaTemplate;
        this.resolvedTopic = properties.kafka().resolvedTopic();
    }

    public void publish(CaseResolvedEvent event) {
        // keyed by accountId to preserve ordering per account across partitions
        kafkaTemplate.send(resolvedTopic, event.accountId(), event)
                .whenComplete((result, ex) -> {
                    if (ex != null) {
                        log.error("Failed to publish CaseResolvedEvent caseId={} accountId={}",
                                event.caseId(), maskAccount(event.accountId()), ex);
                    } else {
                        log.info("Published CaseResolvedEvent caseId={} topic={} partition={} offset={}",
                                event.caseId(), resolvedTopic,
                                result.getRecordMetadata().partition(),
                                result.getRecordMetadata().offset());
                    }
                });
    }

    private String maskAccount(String accountId) {
        if (accountId == null || accountId.length() < 4) return "****";
        return "*".repeat(accountId.length() - 4) + accountId.substring(accountId.length() - 4);
    }
}
