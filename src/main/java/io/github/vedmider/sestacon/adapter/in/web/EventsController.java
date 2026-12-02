package io.github.vedmider.sestacon.adapter.in.web;

import io.github.vedmider.sestacon.domain.port.in.IndexEventUseCase;
import io.github.vedmider.sestacon.domain.port.out.DriftStore;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Inbox for Dylext repo.index.updated events, relayed by the gateway (S4.8). */
@RestController
@RequestMapping("/api/events")
@Tag(name = "Events", description = "Code index events: link re-binding and staleness")
public class EventsController {

    private final IndexEventUseCase events;
    private final String role;

    public EventsController(IndexEventUseCase events, @Value("${app.events.role:indexer}") String role) {
        this.events = events;
        this.role = role;
    }

    @PostMapping
    @Operation(summary = "Consume one repo.index.updated event", description = "Idempotent by eventId. Requires "
            + "the indexer role in X-Roles.")
    public IndexEventUseCase.Result consume(@RequestBody IndexEventUseCase.Event event,
                                            @RequestHeader(value = "X-Roles", required = false) String roles) {
        if (!RoleHeader.parse(roles).contains(role)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "the " + role + " role is required");
        }
        try {
            return events.consume(event);
        } catch (IllegalArgumentException bad) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, bad.getMessage());
        }
    }

    @GetMapping("/watermark")
    @Operation(summary = "Reconciliation cursor", description = "lastSeq = highest processed event seq of `source` "
            + "(default dylext; the relay cursor), every source's cursor and the per-repo watermarks.")
    public Map<String, Object> watermark(@RequestParam(value = "source", required = false) String source) {
        String s = source == null || source.isBlank() ? DriftStore.DEFAULT_SOURCE : source;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("lastSeq", events.lastSeq(s));
        out.put("source", s);
        out.put("sources", events.sourceCursors());
        out.put("repos", events.watermarks());
        return out;
    }
}
