package io.github.vedmider.sestacon.adapter.in.web;

import io.github.vedmider.sestacon.domain.port.in.ResolveContextUseCase;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Task context for code work: documents linked to symbols/paths plus intent hits (S4.6). */
@RestController
@RequestMapping("/api/context")
@Tag(name = "Context", description = "Resolve approved documents for target symbols, paths and a task intent")
public class ContextController {

    private final ResolveContextUseCase resolve;

    public ContextController(ResolveContextUseCase resolve) {
        this.resolve = resolve;
    }

    @PostMapping("/resolve")
    @Operation(summary = "Resolve task context",
            description = "Returns sections of approved documents linked to targetSymbols/targetPaths (ingest "
                    + "fields symbols/paths), then taskIntent retrieval hits, within tokenBudget (default 2000). "
                    + "Each section carries docId, docVersion, approvalStatus, stalenessStatus and staleReason. "
                    + "includeWorkingDrafts adds working drafts. X-Roles scopes RBAC. 400 without any target "
                    + "or intent.")
    public ResolveContextUseCase.Response resolve(@RequestBody ResolveContextUseCase.Request request,
                                                  @RequestHeader(value = "X-Roles", required = false)
                                                  String rolesHeader) {
        if (request == null) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.BAD_REQUEST, "request body required");
        }
        try {
            return resolve.resolve(request, RoleHeader.parse(rolesHeader));
        } catch (IllegalArgumentException bad) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.BAD_REQUEST, bad.getMessage());
        }
    }
}
