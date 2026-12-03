package io.github.vedmider.sestacon.adapter.in.web;

import io.github.vedmider.sestacon.domain.model.KnowledgeLinks;
import io.github.vedmider.sestacon.domain.port.in.DocumentLifecycleUseCase;
import io.github.vedmider.sestacon.domain.port.in.DocumentLifecycleUseCase.Draft;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Draft lifecycle: save/update working documents, promote, list by status (S4.7). */
@RestController
@RequestMapping("/api/documents")
@Tag(name = "Lifecycle", description = "Working drafts and approval transitions")
public class LifecycleController {

    private final DocumentLifecycleUseCase lifecycle;

    public LifecycleController(DocumentLifecycleUseCase lifecycle) {
        this.lifecycle = lifecycle;
    }

    public record PromoteRequest(String to) {
    }

    @PostMapping("/{documentId}/working")
    @Operation(summary = "save_working_document", description = "Stores a Markdown draft (approvalStatus "
            + "working, hidden from default retrieval). 409 if the id exists.")
    public Map<String, Object> save(@PathVariable String documentId, @RequestBody Draft draft,
                                    @RequestHeader(value = "X-Roles", required = false) String roles) {
        return guarded(() -> lifecycle.saveWorking(documentId, draft, true, RoleHeader.parse(roles)));
    }

    @PutMapping("/{documentId}/working")
    @Operation(summary = "update_working_document", description = "Replaces a working draft. 404 if absent or "
            + "not readable, 409 if not working. Omitted aclTags keep the draft's ACL.")
    public Map<String, Object> update(@PathVariable String documentId, @RequestBody Draft draft,
                                      @RequestHeader(value = "X-Roles", required = false) String roles) {
        return guarded(() -> lifecycle.saveWorking(documentId, draft, false, RoleHeader.parse(roles)));
    }

    @PostMapping("/{documentId}/promote")
    @Operation(summary = "promote_document", description = "working->approved|historical, approved->historical; "
            + "promoting a draft with supersedes moves that approved doc to historical. 404 unknown or not "
            + "readable, 409 for any other transition.")
    public DocumentLifecycleUseCase.Transition promote(@PathVariable String documentId,
                                                       @RequestBody(required = false) PromoteRequest request,
                                                       @RequestHeader(value = "X-Roles", required = false)
                                                       String roles) {
        return guarded(() -> lifecycle.promote(documentId, request == null ? null : request.to(),
                RoleHeader.parse(roles)));
    }

    @GetMapping("/{documentId}/transitions")
    @Operation(summary = "Approval history", description = "Who moved the document between approval states and "
            + "when, oldest first. 404 unknown or not readable.")
    public List<Map<String, Object>> transitions(@PathVariable String documentId,
                                                 @RequestHeader(value = "X-Roles", required = false) String roles) {
        return guarded(() -> lifecycle.transitions(documentId, RoleHeader.parse(roles)));
    }

    @GetMapping
    @Operation(summary = "List documents by approval status", description = "Readable documents whose status is "
            + "in approvalStatus (comma list, default working).")
    public List<Map<String, Object>> list(@RequestParam(value = "approvalStatus", required = false) String statuses,
                                          @RequestHeader(value = "X-Roles", required = false) String roles) {
        List<String> wanted = KnowledgeLinks.split(statuses == null ? List.of() : List.of(statuses));
        if (wanted.stream().anyMatch(s -> !KnowledgeLinks.STATUSES.contains(s))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "approvalStatus must be in "
                    + KnowledgeLinks.STATUSES);
        }
        return lifecycle.list(wanted, RoleHeader.parse(roles));
    }

    private static <T> T guarded(Supplier<T> call) {
        try {
            return call.get();
        } catch (DocumentLifecycleUseCase.NotFound e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, e.getMessage());
        } catch (DocumentLifecycleUseCase.Conflict e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, e.getMessage());
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }
}
