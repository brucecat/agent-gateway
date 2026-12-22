package io.agentgateway.consumer.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentgateway.consumer.api.ApiError;
import io.agentgateway.consumer.config.ConsumerProperties;
import io.agentgateway.consumer.metrics.ConsumerMetrics;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * Two independent trust boundaries:
 * <ul>
 *   <li>{@code /internal/**} (event ingest, replay) requires {@code X-Internal-Token};</li>
 *   <li>{@code /analytics/**} (admin queries) requires {@code X-Admin-Token}.</li>
 * </ul>
 * {@code /actuator/**} and everything else is left untouched (actuator exposure
 * is controlled by {@code management.endpoints.web.exposure.include}). Expected
 * tokens come from configuration only. Comparison is constant-time.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class TokenAuthFilter extends OncePerRequestFilter {

    private static final String INTERNAL_PREFIX = "/internal/";
    private static final String ANALYTICS_PREFIX = "/analytics/";
    private static final String INTERNAL_TOKEN_HEADER = "X-Internal-Token";
    private static final String ADMIN_TOKEN_HEADER = "X-Admin-Token";

    private final ConsumerProperties properties;
    private final ObjectMapper objectMapper;
    private final ConsumerMetrics metrics;

    public TokenAuthFilter(ConsumerProperties properties, ObjectMapper objectMapper, ConsumerMetrics metrics) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.metrics = metrics;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        String path = request.getRequestURI();
        if (path.startsWith(INTERNAL_PREFIX)) {
            if (!tokenMatches(request.getHeader(INTERNAL_TOKEN_HEADER), properties.getInternalToken())) {
                metrics.recordIngestFailure();
                reject(response, "Missing or invalid X-Internal-Token");
                return;
            }
        } else if (path.startsWith(ANALYTICS_PREFIX)) {
            if (!tokenMatches(request.getHeader(ADMIN_TOKEN_HEADER), properties.getAdminToken())) {
                reject(response, "Missing or invalid X-Admin-Token");
                return;
            }
        }
        filterChain.doFilter(request, response);
    }

    private void reject(HttpServletResponse response, String message) throws IOException {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        objectMapper.writeValue(response.getWriter(), ApiError.of("UNAUTHORIZED", message));
    }

    private static boolean tokenMatches(String supplied, String expected) {
        if (supplied == null || supplied.isBlank() || expected == null || expected.isBlank()) {
            return false;
        }
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                supplied.getBytes(StandardCharsets.UTF_8));
    }
}
