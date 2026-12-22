package io.agentgateway.controlplane.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentgateway.common.model.GatewaySnapshot;
import io.agentgateway.controlplane.config.GatewayControlPlaneProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Optional APISIX edge sync. APISIX terminates TLS and forwards /v1/* to the
 * Agent policy data plane. Agent-specific policy (key auth, quota, circuit
 * breaking, streaming accounting) stays in the data plane, so APISIX never has
 * to be reconfigured per tenant. The upstream and route are still pushed
 * dynamically by this control plane on every config publish.
 *
 * <p>Enable with gateway.apisix.enabled=true. The Admin API key is read from
 * gateway.apisix.admin-key (supply it via an environment variable in production).</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ApisixSyncService {

    private final GatewayControlPlaneProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

    public void sync(GatewaySnapshot snapshot) {
        GatewayControlPlaneProperties.Apisix config = properties.getApisix();
        if (!config.isEnabled()) {
            return;
        }
        if (config.getAdminKey() == null || config.getAdminKey().isBlank()) {
            throw new IllegalStateException("gateway.apisix.admin-key is empty");
        }
        String base = stripTrailingSlash(config.getAdminUrl());
        Map<String, Integer> nodes = parseNodes(config.getDataPlaneNodes());
        if (nodes.isEmpty()) {
            throw new IllegalStateException("gateway.apisix.data-plane-nodes is empty");
        }
        Map<String, Object> upstream = new LinkedHashMap<>();
        upstream.put("name", config.getUpstreamId());
        upstream.put("desc", "Managed by agent-gateway control plane");
        upstream.put("type", "roundrobin");
        upstream.put("scheme", "http");
        upstream.put("nodes", nodes);
        upstream.put("timeout", Map.of("connect", 3, "send", 120, "read", 120));
        upstream.put("pass_host", "node");

        Map<String, Object> route = new LinkedHashMap<>();
        route.put("name", config.getRouteId());
        route.put("desc", "Managed by agent-gateway control plane; config version " + snapshot.version());
        route.put("uri", "/v1/*");
        route.put("upstream_id", config.getUpstreamId());
        route.put("enable_websocket", true);
        route.put("status", 1);

        put(base + "/apisix/admin/upstreams/" + config.getUpstreamId(), upstream, config.getAdminKey());
        put(base + "/apisix/admin/routes/" + config.getRouteId(), route, config.getAdminKey());
    }

    private void put(String url, Object body, String adminKey) {
        try {
            String json = objectMapper.writeValueAsString(body);
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(5))
                    .header("X-API-KEY", adminKey)
                    .header("Content-Type", "application/json")
                    .PUT(HttpRequest.BodyPublishers.ofString(json))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new IllegalStateException("APISIX admin returned " + response.statusCode() + ": "
                        + abbreviate(response.body()));
            }
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Cannot serialize APISIX payload", ex);
        } catch (IOException ex) {
            throw new IllegalStateException("APISIX admin request failed", ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("APISIX admin request interrupted", ex);
        }
    }

    private Map<String, Integer> parseNodes(String value) {
        Map<String, Integer> nodes = new LinkedHashMap<>();
        if (value == null) {
            return nodes;
        }
        for (String token : value.split(",")) {
            String trimmed = token.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            String[] parts = trimmed.split(":");
            if (parts.length == 2) {
                nodes.put(parts[0] + ":" + parts[1], 1);
            } else if (parts.length == 3) {
                nodes.put(parts[0] + ":" + parts[1], Integer.parseInt(parts[2]));
            } else {
                throw new IllegalArgumentException("Invalid data-plane node: " + trimmed);
            }
        }
        return nodes;
    }

    private static String stripTrailingSlash(String value) {
        return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
    }

    private static String abbreviate(String value) {
        if (value == null) {
            return "";
        }
        return value.length() > 300 ? value.substring(0, 300) : value;
    }
}
