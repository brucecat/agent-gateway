package io.agentgateway.dataplane.routing;

import io.agentgateway.common.GatewayErrorCodes;
import io.agentgateway.common.model.AgentRouteConfig;
import io.agentgateway.common.model.GatewaySnapshot;
import io.agentgateway.common.model.ModelRouteConfig;
import io.agentgateway.common.model.ToolRouteConfig;
import io.agentgateway.dataplane.auth.AuthContext;
import io.agentgateway.dataplane.config.ConfigManager;
import io.agentgateway.dataplane.policy.PermissionService;
import io.agentgateway.dataplane.support.GatewayException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Function;
import java.util.function.ToIntFunction;

/**
 * Resolves tenant-specific and weighted routes. Primary attempts are ordered by
 * weight; configured fallback targets are appended last. The proxy only moves to
 * the next target when the current one is circuit-open or fails before response
 * headers are sent.
 */
@Service
@RequiredArgsConstructor
public class RouteResolver {

    private final ConfigManager configManager;
    private final PermissionService permissionService;

    public List<ProxyTarget> resolveAgent(AuthContext auth, String agentId, Operation operation) {
        GatewaySnapshot snapshot = configManager.requireSnapshot();
        List<AgentRouteConfig> all = snapshot.agentRoutes() == null ? List.of() : snapshot.agentRoutes();
        List<AgentRouteConfig> candidates = all.stream()
                .filter(AgentRouteConfig::enabled)
                .filter(route -> route.agentId().equals(agentId))
                .filter(route -> route.tenantId() == null || route.tenantId().equals(auth.tenantId()))
                .toList();
        boolean hasTenantSpecific = candidates.stream().anyMatch(route -> route.tenantId() != null);
        List<AgentRouteConfig> selected = candidates.stream()
                .filter(route -> !hasTenantSpecific || route.tenantId() != null)
                .filter(route -> urlFor(route, operation) != null)
                .toList();
        if (selected.isEmpty()) {
            throw new GatewayException(HttpStatus.NOT_FOUND, GatewayErrorCodes.AGENT_NOT_FOUND,
                    "No route is configured for agent " + agentId
                            + (operation == Operation.RUN ? "" : " with " + operation.name().toLowerCase() + " support"));
        }
        List<AgentRouteConfig> ordered = weightedOrder(selected, AgentRouteConfig::weight);
        List<ProxyTarget> targets = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (AgentRouteConfig route : ordered) {
            String url = urlFor(route, operation);
            String key = "agent:" + agentId + ":" + route.id();
            targets.add(new ProxyTarget(url, key, key, false, null));
            seen.add(url);
        }
        if (auth.policy().isAgentFallbackEnabled()) {
            for (AgentRouteConfig route : ordered) {
                String fallbackUrl = fallbackUrlFor(route, operation);
                if (fallbackUrl != null && seen.add(fallbackUrl)) {
                    String key = "agent:" + agentId + ":fallback:" + route.id();
                    targets.add(new ProxyTarget(fallbackUrl, key, key, true, null));
                }
            }
        }
        return targets;
    }

    public List<ProxyTarget> resolveModel(AuthContext auth, String requestedModel) {
        GatewaySnapshot snapshot = configManager.requireSnapshot();
        Map<String, List<ModelRouteConfig>> groups = new LinkedHashMap<>();
        for (ModelRouteConfig route : snapshot.modelRoutes() == null ? List.<ModelRouteConfig>of()
                : snapshot.modelRoutes()) {
            if (route.enabled()) {
                groups.computeIfAbsent(route.modelName(), key -> new ArrayList<>()).add(route);
            }
        }
        List<ModelRouteConfig> primary = groups.get(requestedModel);
        if (primary == null || primary.isEmpty()) {
            throw new GatewayException(HttpStatus.NOT_FOUND, GatewayErrorCodes.MODEL_NOT_FOUND,
                    "No route is configured for model " + requestedModel);
        }
        List<ProxyTarget> targets = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (ModelRouteConfig route : weightedOrder(primary, ModelRouteConfig::weight)) {
            String key = "llm:" + route.modelName() + ":" + route.id();
            targets.add(new ProxyTarget(route.upstreamUrl(), key, key, false, route.modelName()));
            seen.add(route.upstreamUrl());
        }

        String fallbackModel = primary.stream().map(ModelRouteConfig::fallbackModel)
                .filter(model -> model != null && !model.isBlank()).findFirst().orElse(null);
        if (auth.policy().isModelFallbackEnabled() && fallbackModel != null
                && !fallbackModel.equals(requestedModel)
                && permissionService.isModelAllowed(auth, fallbackModel)) {
            List<ModelRouteConfig> fallback = groups.get(fallbackModel);
            if (fallback != null) {
                for (ModelRouteConfig route : weightedOrder(fallback, ModelRouteConfig::weight)) {
                    if (seen.add(route.upstreamUrl())) {
                        String key = "llm:" + route.modelName() + ":" + route.id();
                        targets.add(new ProxyTarget(route.upstreamUrl(), key, key, true, route.modelName()));
                    }
                }
            }
        }
        return targets;
    }

    public ProxyTarget resolveTool(String toolName) {
        GatewaySnapshot snapshot = configManager.requireSnapshot();
        ToolRouteConfig route = (snapshot.toolRoutes() == null ? List.<ToolRouteConfig>of() : snapshot.toolRoutes())
                .stream()
                .filter(ToolRouteConfig::enabled)
                .filter(candidate -> candidate.toolName().equals(toolName))
                .findFirst()
                .orElseThrow(() -> new GatewayException(HttpStatus.NOT_FOUND, GatewayErrorCodes.TOOL_NOT_FOUND,
                        "No route is configured for tool " + toolName));
        String label = "tool:" + toolName;
        return new ProxyTarget(route.upstreamUrl(), label, label, false, null);
    }

    public ToolRouteConfig requireToolRoute(String toolName) {
        GatewaySnapshot snapshot = configManager.requireSnapshot();
        return (snapshot.toolRoutes() == null ? List.<ToolRouteConfig>of() : snapshot.toolRoutes()).stream()
                .filter(ToolRouteConfig::enabled)
                .filter(candidate -> candidate.toolName().equals(toolName))
                .findFirst()
                .orElseThrow(() -> new GatewayException(HttpStatus.NOT_FOUND, GatewayErrorCodes.TOOL_NOT_FOUND,
                        "No route is configured for tool " + toolName));
    }

    private static String urlFor(AgentRouteConfig route, Operation operation) {
        return switch (operation) {
            case RUN -> route.upstreamUrl();
            case STREAM -> route.streamUrl();
            case WEBSOCKET -> route.wsUrl();
        };
    }

    private static String fallbackUrlFor(AgentRouteConfig route, Operation operation) {
        return switch (operation) {
            case RUN -> route.fallbackUrl();
            case STREAM -> route.fallbackStreamUrl();
            case WEBSOCKET -> route.fallbackWsUrl();
        };
    }

    private static <T> List<T> weightedOrder(List<T> candidates, ToIntFunction<T> weightExtractor) {
        List<T> remaining = new ArrayList<>(candidates);
        List<T> ordered = new ArrayList<>(candidates.size());
        while (!remaining.isEmpty()) {
            long total = 0;
            for (T candidate : remaining) {
                total += Math.max(1, weightExtractor.applyAsInt(candidate));
            }
            long pick = ThreadLocalRandom.current().nextLong(total);
            long running = 0;
            int chosen = 0;
            for (int i = 0; i < remaining.size(); i++) {
                running += Math.max(1, weightExtractor.applyAsInt(remaining.get(i)));
                if (pick < running) {
                    chosen = i;
                    break;
                }
            }
            ordered.add(remaining.remove(chosen));
        }
        return ordered;
    }
}
