package com.example.actone.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@ConfigurationProperties(prefix = "actone")
@Validated
public record ActOneProperties(
        @Valid Kafka kafka,
        @Valid Enrichment enrichment
) {

    public record Kafka(
            @NotBlank String alertsTopic,
            @NotBlank String resolvedTopic,
            @NotBlank String dltTopic,
            @Min(1) int concurrency
    ) {}

    public record Enrichment(
            @NotBlank String idbBaseUrl,
            @Positive int connectTimeoutMs,
            @Positive int readTimeoutMs
    ) {}
}
