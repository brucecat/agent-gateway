package io.agentgateway.dataplane.config;

import io.agentgateway.common.GatewayErrorCodes;
import io.agentgateway.dataplane.support.ErrorResponseWriter;
import io.agentgateway.dataplane.support.GatewayAttributes;
import io.agentgateway.dataplane.support.TraceSupport;
import lombok.RequiredArgsConstructor;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

import java.net.InetSocketAddress;
import java.util.UUID;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
@RequiredArgsConstructor
public class GatewayWebFilter implements WebFilter {

    private final DataPlaneProperties properties;
    private final ErrorResponseWriter errorResponseWriter;

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();
        TraceSupport.TraceIds trace = TraceSupport.resolve(request.getHeaders().getFirst("X-Trace-Id"),
                request.getHeaders().getFirst("traceparent"));
        String requestId = UUID.randomUUID().toString();
        exchange.getAttributes().put(GatewayAttributes.TRACE_ID, trace.traceId());
        exchange.getAttributes().put(GatewayAttributes.TRACE_PARENT, trace.traceParent());
        exchange.getAttributes().put(GatewayAttributes.REQUEST_ID, requestId);
        exchange.getAttributes().put(GatewayAttributes.START_NANOS, System.nanoTime());
        exchange.getAttributes().put(GatewayAttributes.CLIENT_IP, clientIp(request));

        HttpHeaders responseHeaders = exchange.getResponse().getHeaders();
        responseHeaders.set("X-Trace-Id", trace.traceId());
        responseHeaders.set("X-Request-Id", requestId);
        responseHeaders.set("X-Content-Type-Options", "nosniff");
        responseHeaders.set("X-Frame-Options", "DENY");
        responseHeaders.set("Referrer-Policy", "no-referrer");

        boolean secure = isSecure(request);
        if (secure) {
            responseHeaders.set("Strict-Transport-Security", "max-age=31536000; includeSubDomains");
        }
        if (properties.getSecurity().isRequireHttps() && !secure) {
            return errorResponseWriter.write(exchange, HttpStatus.UPGRADE_REQUIRED, GatewayErrorCodes.HTTPS_REQUIRED,
                    "HTTPS is required", null, null);
        }
        String contentLength = request.getHeaders().getFirst(HttpHeaders.CONTENT_LENGTH);
        if (contentLength != null) {
            try {
                if (Long.parseLong(contentLength) > properties.getSecurity().getMaxRequestBytes()) {
                    return errorResponseWriter.write(exchange, HttpStatus.PAYLOAD_TOO_LARGE,
                            GatewayErrorCodes.PAYLOAD_TOO_LARGE, "Request body is too large", null, null);
                }
            } catch (NumberFormatException ignored) {
                // Let normal request parsing reject a malformed Content-Length.
            }
        }
        return chain.filter(exchange);
    }

    private boolean isSecure(ServerHttpRequest request) {
        if (request.getURI().getScheme() != null && request.getURI().getScheme().equalsIgnoreCase("https")) {
            return true;
        }
        if (!properties.getSecurity().isTrustForwardedHeaders()) {
            return false;
        }
        String forwardedProto = request.getHeaders().getFirst("X-Forwarded-Proto");
        return forwardedProto != null && forwardedProto.equalsIgnoreCase("https");
    }

    private String clientIp(ServerHttpRequest request) {
        if (properties.getSecurity().isTrustForwardedHeaders()) {
            String forwarded = request.getHeaders().getFirst("X-Forwarded-For");
            if (forwarded != null && !forwarded.isBlank()) {
                String first = forwarded.split(",")[0].trim();
                if (!first.isEmpty()) {
                    return first;
                }
            }
        }
        InetSocketAddress remote = request.getRemoteAddress();
        if (remote == null || remote.getAddress() == null) {
            return "unknown";
        }
        return remote.getAddress().getHostAddress();
    }
}
