package com.example.actone.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;

@Configuration
public class MongoConfig {

    /**
     * Programmatic index creation — never rely on auto-index-creation in production.
     * Called once at startup via ApplicationRunner (wired in KafkaConfig to avoid circular deps).
     */
    @Bean
    public MongoIndexInitializer mongoIndexInitializer(MongoTemplate mongoTemplate) {
        return new MongoIndexInitializer(mongoTemplate);
    }

    public static final class MongoIndexInitializer {

        private final MongoTemplate mongoTemplate;

        public MongoIndexInitializer(MongoTemplate mongoTemplate) {
            this.mongoTemplate = mongoTemplate;
        }

        public void ensureIndexes() {
            var ops = mongoTemplate.indexOps("cases");

            ops.ensureIndex(new Index().on("accountId", Sort.Direction.ASC).named("idx_account_id"));
            ops.ensureIndex(new Index().on("status", Sort.Direction.ASC).named("idx_status"));
            ops.ensureIndex(new Index().on("alertId", Sort.Direction.ASC).unique().named("idx_alert_id_unique"));
            ops.ensureIndex(new Index().on("createdAt", Sort.Direction.DESC).named("idx_created_at"));
            ops.ensureIndex(
                    new Index()
                            .on("status", Sort.Direction.ASC)
                            .on("riskTier", Sort.Direction.ASC)
                            .on("createdAt", Sort.Direction.DESC)
                            .named("idx_status_risk_created")
            );
        }
    }
}
