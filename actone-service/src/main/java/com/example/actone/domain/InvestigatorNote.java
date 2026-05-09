package com.example.actone.domain;

import java.time.Instant;

public record InvestigatorNote(
        String author,
        String content,
        Instant addedAt
) {

    public static InvestigatorNote of(String author, String content) {
        return new InvestigatorNote(author, content, Instant.now());
    }
}
