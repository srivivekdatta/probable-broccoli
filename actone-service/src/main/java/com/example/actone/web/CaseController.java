package com.example.actone.web;

import com.example.actone.domain.CaseStatus;
import com.example.actone.service.CaseLifecycleService;
import com.example.actone.web.dto.AddNoteRequest;
import com.example.actone.web.dto.AssignCaseRequest;
import com.example.actone.web.dto.CaseResponse;
import com.example.actone.web.dto.UpdateStatusRequest;
import jakarta.validation.Valid;
import org.slf4j.MDC;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.lang.NonNull;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping(value = "/api/v1/cases", produces = MediaType.APPLICATION_JSON_VALUE)
public class CaseController {

    private final CaseLifecycleService caseLifecycleService;

    public CaseController(CaseLifecycleService caseLifecycleService) {
        this.caseLifecycleService = caseLifecycleService;
    }

    @GetMapping
    public ResponseEntity<Page<CaseResponse>> listCases(
            @RequestParam(defaultValue = "OPEN") CaseStatus status,
            @PageableDefault(size = 25, sort = "createdAt") Pageable pageable) {

        var page = caseLifecycleService.listByStatus(status, pageable)
                .map(CaseResponse::from);
        return ResponseEntity.ok(page);
    }

    @GetMapping("/{caseId}")
    public ResponseEntity<CaseResponse> getCase(@PathVariable @NonNull String caseId) {
        try (var ignored = MDC.putCloseable("caseId", caseId)) {
            return ResponseEntity.ok(CaseResponse.from(caseLifecycleService.getCase(caseId)));
        }
    }

    @PatchMapping(value = "/{caseId}/status", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<CaseResponse> updateStatus(
            @PathVariable String caseId,
            @RequestBody @Valid UpdateStatusRequest request,
            @AuthenticationPrincipal UserDetails principal) {

        try (var ignored = MDC.putCloseable("caseId", caseId)) {
            var updated = caseLifecycleService.transitionStatus(caseId, request.status(),
                    principal.getUsername());
            return ResponseEntity.ok(CaseResponse.from(updated));
        }
    }

    @PostMapping(value = "/{caseId}/notes", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<CaseResponse> addNote(
            @PathVariable String caseId,
            @RequestBody @Valid AddNoteRequest request,
            @AuthenticationPrincipal UserDetails principal) {

        try (var ignored = MDC.putCloseable("caseId", caseId)) {
            var updated = caseLifecycleService.addNote(caseId, principal.getUsername(),
                    request.content());
            return ResponseEntity.ok(CaseResponse.from(updated));
        }
    }

    @PatchMapping(value = "/{caseId}/assign", consumes = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasAnyRole('SUPERVISOR', 'ADMIN')")
    public ResponseEntity<CaseResponse> assignCase(
            @PathVariable String caseId,
            @RequestBody @Valid AssignCaseRequest request,
            @AuthenticationPrincipal UserDetails principal) {

        try (var ignored = MDC.putCloseable("caseId", caseId)) {
            var updated = caseLifecycleService.assignCase(caseId, request.assignee(),
                    principal.getUsername());
            return ResponseEntity.ok(CaseResponse.from(updated));
        }
    }
}
