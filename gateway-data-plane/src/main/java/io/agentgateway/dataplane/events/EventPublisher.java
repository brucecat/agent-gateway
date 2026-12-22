package io.agentgateway.dataplane.events;

import io.agentgateway.common.events.AuditEvent;
import io.agentgateway.common.events.UsageEvent;
import reactor.core.publisher.Mono;

/**
 * Non-blocking event publication. Implementations must still callers a Mono
 * that completes after the transport attempt or local spooling, never after a
 * synchronous database write on the hot path.
 */
public interface EventPublisher {

    Mono<Void> publishUsage(UsageEvent event);

    Mono<Void> publishAudit(AuditEvent event);
}
