package com.example.actone.web.dto;

import com.example.actone.domain.CaseStatus;
import jakarta.validation.constraints.NotNull;

public record UpdateStatusRequest(
        @NotNull CaseStatus status
) {}
