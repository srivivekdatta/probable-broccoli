package com.example.actone.web.dto;

import jakarta.validation.constraints.NotBlank;

public record AssignCaseRequest(
        @NotBlank String assignee
) {}
