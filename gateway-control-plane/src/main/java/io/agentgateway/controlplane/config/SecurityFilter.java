package io.agentgateway.controlplane.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentgateway.common.api.ErrorEnvelope;
import io.agentgateway.controlplane.support.TraceContext;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * Two independent trust boundaries: /admin/** is for human operators, while
 * /internal/** is for the data plane. Neither is exposed through the public
 * gateway routes in the deployment examples.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
@RequiredArgsConstructor
public class SecurityFilter extends OncePerRequestFilter {

    private final GatewayControlPlaneProperties properties;
    private final ObjectMapper objectMapper;

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        String path = request.getRequestURI();
        boolean adminPath = path.startsWith("/admin/");
        boolean internalPath = path.startsWith("/internal/");
        if (!adminPath && !internalPath) {
            filterChain.doFilter(request, response);
            return;
        }

        String supplied = adminPath ? adminToken(request) : request.getHeader("X-Internal-Token");
        String expected = adminPath ? properties.getAdminToken() : properties.getInternalToken();
        if (!constantTimeEquals(supplied, expected)) {
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
            ErrorEnvelope body = ErrorEnvelope.of("UNAUTHORIZED", "Missing or invalid service credentials",
                    TraceContext.currentTraceId());
            objectMapper.writeValue(response.getWriter(), body);
            return;
        }
        filterChain.doFilter(request, response);
    }

    private static String adminToken(HttpServletRequest request) {
        String header = request.getHeader("X-Admin-Token");
        if (header != null && !header.isBlank()) {
            return header;
        }
        String authorization = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (authorization != null && authorization.startsWith("Bearer ")) {
            return authorization.substring("Bearer ".length());
        }
        return null;
    }

    private static boolean constantTimeEquals(String supplied, String expected) {
        if (supplied == null || expected == null || expected.isBlank()) {
            return false;
        }
        return MessageDigest.isEqual(supplied.getBytes(StandardCharsets.UTF_8),
                expected.getBytes(StandardCharsets.UTF_8));
    }
}
