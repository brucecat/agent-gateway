package io.agentgateway.consumer.api;

import io.agentgateway.common.events.AuditEvent;
import io.agentgateway.common.events.UsageEvent;
import io.agentgateway.consumer.ingest.EventIngestionService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * HTTP ingest fallback / replay entry points. Always available, even when Kafka
 * is enabled. {@code X-Internal-Token} is enforced for {@code /internal/**} by
 * {@code TokenAuthFilter} before requests reach this controller.
 */
@RestController
@RequestMapping("/internal/v1/events")
public class InternalEventController {

    private final EventIngestionService ingestionService;

    public InternalEventController(EventIngestionService ingestionService) {
        this.ingestionService = ingestionService;
    }

    @PostMapping("/usage")
    public ResponseEntity<IngestResponse> ingestUsage(@RequestBody UsageEvent event) {
        ingestionService.ingestUsage(event);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(new IngestResponse(true, event.eventId()));
    }

    @PostMapping("/audit")
    public ResponseEntity<IngestResponse> ingestAudit(@RequestBody AuditEvent event) {
        ingestionService.ingestAudit(event);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(new IngestResponse(true, event.eventId()));
    }
}
