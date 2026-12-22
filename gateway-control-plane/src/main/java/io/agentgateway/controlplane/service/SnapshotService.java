package io.agentgateway.controlplane.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentgateway.common.model.AgentRouteConfig;
import io.agentgateway.common.model.GatewaySnapshot;
import io.agentgateway.common.model.ModelRouteConfig;
import io.agentgateway.common.model.PolicyConfig;
import io.agentgateway.common.model.TenantConfig;
import io.agentgateway.common.model.ToolRouteConfig;
import io.agentgateway.controlplane.api.dto.PublishResponse;
import io.agentgateway.controlplane.domain.AgentRouteEntity;
import io.agentgateway.controlplane.domain.AgentToolGrantEntity;
import io.agentgateway.controlplane.domain.ConfigSnapshotEntity;
import io.agentgateway.controlplane.domain.ConfigStateEntity;
import io.agentgateway.controlplane.domain.GatewayPolicyEntity;
import io.agentgateway.controlplane.domain.ModelRouteEntity;
import io.agentgateway.controlplane.domain.QuotaTemplateEntity;
import io.agentgateway.controlplane.domain.ResourceType;
import io.agentgateway.controlplane.domain.TenantEntity;
import io.agentgateway.controlplane.domain.TenantPermissionEntity;
import io.agentgateway.controlplane.domain.ToolRouteEntity;
import io.agentgateway.controlplane.repository.AgentRouteRepository;
import io.agentgateway.controlplane.repository.AgentToolGrantRepository;
import io.agentgateway.controlplane.repository.ConfigSnapshotRepository;
import io.agentgateway.controlplane.repository.ConfigStateRepository;
import io.agentgateway.controlplane.repository.GatewayPolicyRepository;
import io.agentgateway.controlplane.repository.ModelRouteRepository;
import io.agentgateway.controlplane.repository.QuotaTemplateRepository;
import io.agentgateway.controlplane.repository.TenantPermissionRepository;
import io.agentgateway.controlplane.repository.TenantRepository;
import io.agentgateway.controlplane.repository.ToolRouteRepository;
import io.agentgateway.controlplane.support.ControlPlaneException;
import io.agentgateway.controlplane.support.Hashing;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

@Slf4j
@Service
@RequiredArgsConstructor
public class SnapshotService {

    private final ConfigStateRepository stateRepository;
    private final ConfigSnapshotRepository snapshotRepository;
    private final GatewayPolicyRepository policyRepository;
    private final QuotaTemplateRepository quotaTemplateRepository;
    private final TenantRepository tenantRepository;
    private final TenantPermissionRepository permissionRepository;
    private final AgentToolGrantRepository grantRepository;
    private final AgentRouteRepository agentRouteRepository;
    private final ModelRouteRepository modelRouteRepository;
    private final ToolRouteRepository toolRouteRepository;
    private final PolicyService policyService;
    private final ConfigPublisher configPublisher;
    private final TransactionTemplate transactionTemplate;
    private final ObjectMapper objectMapper;

    public PublishResponse publish() {
        Publication publication = transactionTemplate.execute(status -> {
            ConfigStateEntity state = stateRepository.findForUpdate().orElseGet(() -> {
                ConfigStateEntity created = new ConfigStateEntity();
                created.setId(1L);
                created.setVersion(0L);
                created.setUpdatedAt(Instant.now());
                return stateRepository.save(created);
            });
            state.setVersion(state.getVersion() + 1);
            state.setUpdatedAt(Instant.now());
            stateRepository.save(state);

            GatewaySnapshot snapshot = build(state.getVersion());
            String payload = serialize(snapshot);
            ConfigSnapshotEntity stored = new ConfigSnapshotEntity();
            stored.setVersion(snapshot.version());
            stored.setPayload(payload);
            stored.setChecksum(Hashing.sha256Hex(payload));
            stored.setCreatedAt(Instant.now());
            snapshotRepository.save(stored);
            return new Publication(snapshot, payload);
        });
        if (publication == null) {
            throw new IllegalStateException("Snapshot transaction returned no result");
        }
        ConfigPublisher.PublishResult result = configPublisher.publish(publication.snapshot(), publication.payload());
        log.info("Published config version {} (redis={}, apisix={})", publication.snapshot().version(),
                result.redisPublished(), result.apisixSynced());
        return new PublishResponse(publication.snapshot().version(), publication.snapshot().publishedAt(),
                result.redisPublished(), result.apisixSynced());
    }

    public GatewaySnapshot current() {
        ConfigSnapshotEntity stored = snapshotRepository.findTopByOrderByVersionDesc()
                .orElseThrow(() -> ControlPlaneException.notFound("CONFIG_NOT_READY",
                        "No configuration snapshot has been published"));
        return deserialize(stored.getPayload());
    }

    private GatewaySnapshot build(long version) {
        PolicyConfig globalPolicy = policyService.getGlobalPolicy();
        Instant now = Instant.now();

        Map<Long, String> templateNames = new HashMap<>();
        for (QuotaTemplateEntity template : quotaTemplateRepository.findAll()) {
            templateNames.put(template.getId(), template.getName());
        }
        Map<String, Map<ResourceType, Set<String>>> permissions = new HashMap<>();
        for (TenantPermissionEntity permission : permissionRepository
                .findAllByOrderByTenantIdAscResourceTypeAscResourceIdAsc()) {
            permissions.computeIfAbsent(permission.getTenantId(), key -> new EnumMap<>(ResourceType.class))
                    .computeIfAbsent(permission.getResourceType(), key -> new TreeSet<>())
                    .add(permission.getResourceId());
        }
        Map<String, Set<String>> globalGrants = new TreeMap<>();
        Map<String, Map<String, Set<String>>> tenantGrants = new HashMap<>();
        for (AgentToolGrantEntity grant : grantRepository.findAllByOrderByTenantIdAscAgentIdAscToolNameAsc()) {
            if (grant.getTenantId() == null) {
                globalGrants.computeIfAbsent(grant.getAgentId(), key -> new TreeSet<>()).add(grant.getToolName());
            } else {
                tenantGrants.computeIfAbsent(grant.getTenantId(), key -> new TreeMap<>())
                        .computeIfAbsent(grant.getAgentId(), key -> new TreeSet<>()).add(grant.getToolName());
            }
        }

        List<TenantConfig> tenants = new ArrayList<>();
        for (TenantEntity tenant : tenantRepository.findAllByOrderByTenantIdAsc()) {
            Map<ResourceType, Set<String>> tenantPermissions = permissions.getOrDefault(tenant.getTenantId(),
                    Map.of());
            Map<String, Set<String>> agentAllowedTools = new TreeMap<>();
            for (Map.Entry<String, Set<String>> entry : globalGrants.entrySet()) {
                agentAllowedTools.put(entry.getKey(), new TreeSet<>(entry.getValue()));
            }
            for (Map.Entry<String, Set<String>> entry : tenantGrants
                    .getOrDefault(tenant.getTenantId(), Map.of()).entrySet()) {
                agentAllowedTools.computeIfAbsent(entry.getKey(), key -> new TreeSet<>()).addAll(entry.getValue());
            }
            PolicyConfig effective = policyService.resolveEffectivePolicy(tenant);
            tenants.add(new TenantConfig(tenant.getTenantId(), tenant.getTenantName(), tenant.getStatus(),
                    tenant.getQuotaTemplateId() == null ? null : templateNames.get(tenant.getQuotaTemplateId()),
                    effective,
                    new TreeSet<>(tenantPermissions.getOrDefault(ResourceType.AGENT, Set.of())),
                    new TreeSet<>(tenantPermissions.getOrDefault(ResourceType.TOOL, Set.of())),
                    new TreeSet<>(tenantPermissions.getOrDefault(ResourceType.MODEL, Set.of())),
                    agentAllowedTools));
        }
        tenants.sort(Comparator.comparing(TenantConfig::tenantId));

        List<AgentRouteConfig> agentRoutes = agentRouteRepository.findAllByOrderByIdAsc().stream()
                .filter(AgentRouteEntity::isEnabled)
                .map(route -> new AgentRouteConfig(route.getId(), route.getTenantId(), route.getAgentId(),
                        route.getUpstreamUrl(), route.getStreamUrl(), route.getFallbackUrl(),
                        route.getFallbackStreamUrl(), route.getWsUrl(), route.getFallbackWsUrl(),
                        route.getWeight(), route.isEnabled()))
                .toList();
        List<ModelRouteConfig> modelRoutes = modelRouteRepository.findAllByOrderByIdAsc().stream()
                .filter(ModelRouteEntity::isEnabled)
                .map(route -> new ModelRouteConfig(route.getId(), route.getModelName(), route.getUpstreamUrl(),
                        route.getWeight(), route.isEnabled(), route.getFallbackModel()))
                .toList();
        List<ToolRouteConfig> toolRoutes = toolRouteRepository.findAllByOrderByIdAsc().stream()
                .filter(ToolRouteEntity::isEnabled)
                .map(route -> new ToolRouteConfig(route.getId(), route.getToolName(), route.getUpstreamUrl(),
                        route.getRiskLevel(), route.isEnabled()))
                .toList();

        return new GatewaySnapshot(version, now, globalPolicy, List.copyOf(tenants), agentRoutes, modelRoutes,
                toolRoutes);
    }

    private String serialize(GatewaySnapshot snapshot) {
        try {
            return objectMapper.writeValueAsString(snapshot);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Cannot serialize gateway snapshot", ex);
        }
    }

    private GatewaySnapshot deserialize(String payload) {
        try {
            return objectMapper.readValue(payload, GatewaySnapshot.class);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Stored gateway snapshot is not valid JSON", ex);
        }
    }

    private record Publication(GatewaySnapshot snapshot, String payload) {
    }
}
