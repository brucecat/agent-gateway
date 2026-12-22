package io.agentgateway.controlplane.service;

import io.agentgateway.controlplane.api.dto.AgentRouteRequest;
import io.agentgateway.controlplane.api.dto.CreateTenantRequest;
import io.agentgateway.controlplane.api.dto.KeyCreateRequest;
import io.agentgateway.controlplane.api.dto.ModelRouteRequest;
import io.agentgateway.controlplane.api.dto.QuotaTemplateRequest;
import io.agentgateway.controlplane.api.dto.ToolRouteRequest;
import io.agentgateway.controlplane.config.GatewayControlPlaneProperties;
import io.agentgateway.controlplane.domain.ConfigStateEntity;
import io.agentgateway.controlplane.repository.AgentRouteRepository;
import io.agentgateway.controlplane.repository.ApiKeyRepository;
import io.agentgateway.controlplane.repository.AgentToolGrantRepository;
import io.agentgateway.controlplane.repository.ConfigStateRepository;
import io.agentgateway.controlplane.repository.ModelRouteRepository;
import io.agentgateway.controlplane.repository.QuotaTemplateRepository;
import io.agentgateway.controlplane.repository.TenantRepository;
import io.agentgateway.controlplane.repository.ToolRouteRepository;
import io.agentgateway.controlplane.support.Hashing;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Slf4j
@Component
@RequiredArgsConstructor
public class BootstrapService implements ApplicationRunner {

    private final GatewayControlPlaneProperties properties;
    private final PolicyService policyService;
    private final QuotaTemplateService quotaTemplateService;
    private final QuotaTemplateRepository quotaTemplateRepository;
    private final TenantService tenantService;
    private final TenantRepository tenantRepository;
    private final ApiKeyService apiKeyService;
    private final ApiKeyRepository apiKeyRepository;
    private final RouteService routeService;
    private final AgentRouteRepository agentRouteRepository;
    private final ModelRouteRepository modelRouteRepository;
    private final ToolRouteRepository toolRouteRepository;
    private final AgentToolGrantRepository grantRepository;
    private final ConfigStateRepository stateRepository;
    private final SnapshotService snapshotService;

    @Override
    public void run(ApplicationArguments args) {
        bootstrap();
    }

    public void bootstrap() {
        policyService.ensureGlobalPolicy();
        ensureState();
        ensureTemplates();
        if (properties.getDemo().isSeed()) {
            seedDemo();
        }
        snapshotService.publish();
    }

    private void ensureState() {
        if (stateRepository.findById(1L).isEmpty()) {
            ConfigStateEntity state = new ConfigStateEntity();
            state.setId(1L);
            state.setVersion(0L);
            state.setUpdatedAt(Instant.now());
            stateRepository.save(state);
        }
    }

    private void ensureTemplates() {
        ensureTemplate("free", "Free tier for demos and small integrations", 5, 1_000, 100_000, 5);
        ensureTemplate("pro", "Production tier", 50, 100_000, 5_000_000, 100);
        ensureTemplate("enterprise", "High-volume enterprise tier", 500, 10_000_000, 500_000_000, 1_000);
    }

    private void ensureTemplate(String name, String description, int qps, long requests, long tokens, int sse) {
        if (!quotaTemplateRepository.existsByName(name)) {
            quotaTemplateService.create(new QuotaTemplateRequest(name, description, qps, requests, tokens, sse),
                    "bootstrap");
        }
    }

    private void seedDemo() {
        GatewayControlPlaneProperties.Demo demo = properties.getDemo();
        String base = stripTrailingSlash(demo.getUpstreamBaseUrl());
        String wsBase = base.startsWith("https") ? "wss" + base.substring(5)
                : base.startsWith("http") ? "ws" + base.substring(4) : base;

        if (agentRouteRepository.count() == 0) {
            Map<String, String> agentFallbacks = new LinkedHashMap<>();
            agentFallbacks.put("support-bot", "rag-fallback");
            for (String agent : List.of("support-bot", "research-bot", "sales-bot", "ops-bot", "error-bot",
                    "rag-fallback")) {
                String fallback = agentFallbacks.get(agent);
                routeService.createAgentRoute(new AgentRouteRequest(null, agent,
                        base + "/agents/" + agent + "/run",
                        base + "/agents/" + agent + "/stream",
                        fallback == null ? null : base + "/agents/" + fallback + "/run",
                        fallback == null ? null : base + "/agents/" + fallback + "/stream",
                        wsBase + "/agents/" + agent + "/ws",
                        fallback == null ? null : wsBase + "/agents/" + fallback + "/ws",
                        100, true), "bootstrap");
            }
        }
        if (modelRouteRepository.count() == 0) {
            routeService.createModelRoute(new ModelRouteRequest("gpt-4o",
                    base + "/llm/chat/completions?provider=primary", 80, true, "gpt-4o-mini"), "bootstrap");
            routeService.createModelRoute(new ModelRouteRequest("gpt-4o",
                    base + "/llm/chat/completions?provider=canary", 20, true, "gpt-4o-mini"), "bootstrap");
            routeService.createModelRoute(new ModelRouteRequest("gpt-4o-mini",
                    base + "/llm/chat/completions?provider=mini", 100, true, "claude-3-5-sonnet"), "bootstrap");
            routeService.createModelRoute(new ModelRouteRequest("claude-3-5-sonnet",
                    base + "/llm/chat/completions?provider=anthropic", 100, true, "gpt-4o-mini"), "bootstrap");
        }
        if (toolRouteRepository.count() == 0) {
            routeService.createToolRoute(new ToolRouteRequest("search_knowledge",
                    base + "/tools/search_knowledge/call", io.agentgateway.common.model.RiskLevel.LOW, true),
                    "bootstrap");
            routeService.createToolRoute(new ToolRouteRequest("get_weather",
                    base + "/tools/get_weather/call", io.agentgateway.common.model.RiskLevel.LOW, true),
                    "bootstrap");
            routeService.createToolRoute(new ToolRouteRequest("send_email",
                    base + "/tools/send_email/call", io.agentgateway.common.model.RiskLevel.MEDIUM, true),
                    "bootstrap");
            routeService.createToolRoute(new ToolRouteRequest("delete_account",
                    base + "/tools/delete_account/call", io.agentgateway.common.model.RiskLevel.CRITICAL, true),
                    "bootstrap");
        }

        if (tenantRepository.findByTenantId("t-10001").isEmpty()) {
            Map<String, List<String>> grants = new LinkedHashMap<>();
            grants.put("support-bot", List.of("search_knowledge", "get_weather", "send_email"));
            grants.put("research-bot", List.of("search_knowledge", "get_weather"));
            grants.put("sales-bot", List.of("search_knowledge", "send_email"));
            grants.put("ops-bot", List.of("search_knowledge", "delete_account"));
            grants.put("error-bot", List.of("search_knowledge"));
            tenantService.create(new CreateTenantRequest("t-10001", "Acme AI", "ops@acme.example", "pro",
                    List.of("support-bot", "research-bot", "sales-bot", "ops-bot", "error-bot", "rag-fallback"),
                    List.of("search_knowledge", "get_weather", "send_email", "delete_account"),
                    List.of("gpt-4o", "gpt-4o-mini", "claude-3-5-sonnet"), grants), "bootstrap");
        }
        if (tenantRepository.findByTenantId("t-10002").isEmpty()) {
            tenantService.create(new CreateTenantRequest("t-10002", "Beta Labs", "ops@beta.example", "free",
                    List.of("support-bot"), List.of("search_knowledge", "get_weather"),
                    List.of("gpt-4o-mini"), Map.of("support-bot", List.of("search_knowledge"))), "bootstrap");
        }

        seedKey("t-10001", "Demo primary key", demo.getAccessKeyT10001(),
                "sk_live_demo_10001_primary_secret", null, null, null, null);
        seedKey("t-10001", "Demo support-only key", demo.getAccessKeyT10001Support(),
                "sk_live_demo_10001_support_secret", List.of("support-bot"),
                List.of("search_knowledge", "get_weather", "send_email"), List.of("gpt-4o-mini"), null);
        seedKey("t-10002", "Demo primary key", demo.getAccessKeyT10002(),
                "sk_live_demo_10002_primary_secret", null, null, null, null);
        log.info("Demo tenants/routes/keys are ready when gateway.demo.seed=true");
    }

    private void seedKey(String tenantId, String name, String accessKey, String secretKey, List<String> agents,
                         List<String> tools, List<String> models, List<String> ipWhitelist) {
        if (apiKeyRepository.findByAccessKeyHash(Hashing.sha256Hex(accessKey)).isPresent()) {
            return;
        }
        apiKeyService.createWithMaterial(tenantId, name, accessKey, secretKey, null, ipWhitelist, agents, tools,
                models, null, "bootstrap");
    }

    private static String stripTrailingSlash(String value) {
        return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
    }
}
