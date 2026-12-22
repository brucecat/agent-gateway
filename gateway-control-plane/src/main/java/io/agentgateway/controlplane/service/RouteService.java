package io.agentgateway.controlplane.service;

import io.agentgateway.common.model.RiskLevel;
import io.agentgateway.controlplane.api.dto.AgentRouteRequest;
import io.agentgateway.controlplane.api.dto.ModelRouteRequest;
import io.agentgateway.controlplane.api.dto.ToolRouteRequest;
import io.agentgateway.controlplane.domain.AgentRouteEntity;
import io.agentgateway.controlplane.domain.ModelRouteEntity;
import io.agentgateway.controlplane.domain.ToolRouteEntity;
import io.agentgateway.controlplane.repository.AgentRouteRepository;
import io.agentgateway.controlplane.repository.AgentToolGrantRepository;
import io.agentgateway.controlplane.repository.ModelRouteRepository;
import io.agentgateway.controlplane.repository.ToolRouteRepository;
import io.agentgateway.controlplane.repository.TenantRepository;
import io.agentgateway.controlplane.support.ControlPlaneException;
import io.agentgateway.controlplane.support.Names;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.util.List;

@Service
@RequiredArgsConstructor
public class RouteService {

    private final AgentRouteRepository agentRouteRepository;
    private final ModelRouteRepository modelRouteRepository;
    private final ToolRouteRepository toolRouteRepository;
    private final AgentToolGrantRepository grantRepository;
    private final TenantRepository tenantRepository;
    private final AuditService auditService;

    @Transactional(readOnly = true)
    public List<AgentRouteEntity> listAgentRoutes() {
        return agentRouteRepository.findAllByOrderByIdAsc();
    }

    @Transactional(readOnly = true)
    public List<ModelRouteEntity> listModelRoutes() {
        return modelRouteRepository.findAllByOrderByIdAsc();
    }

    @Transactional(readOnly = true)
    public List<ToolRouteEntity> listToolRoutes() {
        return toolRouteRepository.findAllByOrderByIdAsc();
    }

    @Transactional
    public AgentRouteEntity createAgentRoute(AgentRouteRequest request, String actor) {
        validateAgentRoute(request);
        AgentRouteEntity entity = new AgentRouteEntity();
        applyAgentRoute(entity, request);
        entity = agentRouteRepository.save(entity);
        auditService.record(entity.getTenantId(), actor, "AGENT_ROUTE_CREATE", "agent_route",
                String.valueOf(entity.getId()), "Created route for agent " + entity.getAgentId());
        return entity;
    }

    @Transactional
    public AgentRouteEntity updateAgentRoute(Long id, AgentRouteRequest request, String actor) {
        validateAgentRoute(request);
        AgentRouteEntity entity = agentRouteRepository.findById(id)
                .orElseThrow(() -> ControlPlaneException.notFound("AGENT_ROUTE_NOT_FOUND", "Agent route not found: " + id));
        applyAgentRoute(entity, request);
        entity = agentRouteRepository.save(entity);
        auditService.record(entity.getTenantId(), actor, "AGENT_ROUTE_UPDATE", "agent_route",
                String.valueOf(id), "Updated route for agent " + entity.getAgentId());
        return entity;
    }

    @Transactional
    public void deleteAgentRoute(Long id, String actor) {
        AgentRouteEntity entity = agentRouteRepository.findById(id)
                .orElseThrow(() -> ControlPlaneException.notFound("AGENT_ROUTE_NOT_FOUND", "Agent route not found: " + id));
        agentRouteRepository.delete(entity);
        auditService.record(entity.getTenantId(), actor, "AGENT_ROUTE_DELETE", "agent_route",
                String.valueOf(id), "Deleted route for agent " + entity.getAgentId());
    }

    @Transactional
    public ModelRouteEntity createModelRoute(ModelRouteRequest request, String actor) {
        validateModelRoute(request);
        ModelRouteEntity entity = new ModelRouteEntity();
        applyModelRoute(entity, request);
        entity = modelRouteRepository.save(entity);
        auditService.record(null, actor, "MODEL_ROUTE_CREATE", "model_route",
                String.valueOf(entity.getId()), "Created model route " + entity.getModelName());
        return entity;
    }

    @Transactional
    public ModelRouteEntity updateModelRoute(Long id, ModelRouteRequest request, String actor) {
        validateModelRoute(request);
        ModelRouteEntity entity = modelRouteRepository.findById(id)
                .orElseThrow(() -> ControlPlaneException.notFound("MODEL_ROUTE_NOT_FOUND", "Model route not found: " + id));
        applyModelRoute(entity, request);
        entity = modelRouteRepository.save(entity);
        auditService.record(null, actor, "MODEL_ROUTE_UPDATE", "model_route",
                String.valueOf(id), "Updated model route " + entity.getModelName());
        return entity;
    }

    @Transactional
    public void deleteModelRoute(Long id, String actor) {
        ModelRouteEntity entity = modelRouteRepository.findById(id)
                .orElseThrow(() -> ControlPlaneException.notFound("MODEL_ROUTE_NOT_FOUND", "Model route not found: " + id));
        modelRouteRepository.delete(entity);
        auditService.record(null, actor, "MODEL_ROUTE_DELETE", "model_route",
                String.valueOf(id), "Deleted model route " + entity.getModelName());
    }

    @Transactional
    public ToolRouteEntity createToolRoute(ToolRouteRequest request, String actor) {
        validateToolRoute(request);
        ToolRouteEntity entity = new ToolRouteEntity();
        applyToolRoute(entity, request);
        entity = toolRouteRepository.save(entity);
        auditService.record(null, actor, "TOOL_ROUTE_CREATE", "tool_route",
                String.valueOf(entity.getId()), "Created tool route " + entity.getToolName());
        return entity;
    }

    @Transactional
    public ToolRouteEntity updateToolRoute(Long id, ToolRouteRequest request, String actor) {
        validateToolRoute(request);
        ToolRouteEntity entity = toolRouteRepository.findById(id)
                .orElseThrow(() -> ControlPlaneException.notFound("TOOL_ROUTE_NOT_FOUND", "Tool route not found: " + id));
        applyToolRoute(entity, request);
        entity = toolRouteRepository.save(entity);
        auditService.record(null, actor, "TOOL_ROUTE_UPDATE", "tool_route",
                String.valueOf(id), "Updated tool route " + entity.getToolName());
        return entity;
    }

    @Transactional
    public void deleteToolRoute(Long id, String actor) {
        ToolRouteEntity entity = toolRouteRepository.findById(id)
                .orElseThrow(() -> ControlPlaneException.notFound("TOOL_ROUTE_NOT_FOUND", "Tool route not found: " + id));
        toolRouteRepository.delete(entity);
        grantRepository.deleteByToolName(entity.getToolName());
        auditService.record(null, actor, "TOOL_ROUTE_DELETE", "tool_route",
                String.valueOf(id), "Deleted tool route " + entity.getToolName());
    }

    private void validateAgentRoute(AgentRouteRequest request) {
        Names.requireIdentifier("agent_id", request.agentId());
        if (request.tenantId() != null && !request.tenantId().isBlank()
                && !tenantRepository.existsByTenantId(request.tenantId())) {
            throw ControlPlaneException.notFound("TENANT_NOT_FOUND", "Tenant not found: " + request.tenantId());
        }
        requireHttpUrl("upstream_url", request.upstreamUrl());
        optionalHttpUrl("stream_url", request.streamUrl());
        optionalHttpUrl("fallback_url", request.fallbackUrl());
        optionalHttpUrl("fallback_stream_url", request.fallbackStreamUrl());
        optionalWsUrl("ws_url", request.wsUrl());
        optionalWsUrl("fallback_ws_url", request.fallbackWsUrl());
        initWeight(request.weight());
    }

    private void validateModelRoute(ModelRouteRequest request) {
        Names.requireModelName(request.modelName());
        requireHttpUrl("upstream_url", request.upstreamUrl());
        if (request.fallbackModel() != null && !request.fallbackModel().isBlank()) {
            Names.requireModelName(request.fallbackModel());
        }
        initWeight(request.weight());
    }

    private void validateToolRoute(ToolRouteRequest request) {
        Names.requireIdentifier("tool_name", request.toolName());
        requireHttpUrl("upstream_url", request.upstreamUrl());
        if (request.riskLevel() == null) {
            throw ControlPlaneException.badRequest("INVALID_RISK_LEVEL", "risk_level is required");
        }
    }

    private void applyAgentRoute(AgentRouteEntity entity, AgentRouteRequest request) {
        entity.setTenantId(blankToNull(request.tenantId()));
        entity.setAgentId(request.agentId());
        entity.setUpstreamUrl(request.upstreamUrl());
        entity.setStreamUrl(blankToNull(request.streamUrl()));
        entity.setFallbackUrl(blankToNull(request.fallbackUrl()));
        entity.setFallbackStreamUrl(blankToNull(request.fallbackStreamUrl()));
        entity.setWsUrl(blankToNull(request.wsUrl()));
        entity.setFallbackWsUrl(blankToNull(request.fallbackWsUrl()));
        entity.setWeight(request.weight());
        entity.setEnabled(request.enabled() == null || request.enabled());
    }

    private void applyModelRoute(ModelRouteEntity entity, ModelRouteRequest request) {
        entity.setModelName(request.modelName());
        entity.setUpstreamUrl(request.upstreamUrl());
        entity.setWeight(request.weight());
        entity.setEnabled(request.enabled() == null || request.enabled());
        entity.setFallbackModel(blankToNull(request.fallbackModel()));
    }

    private void applyToolRoute(ToolRouteEntity entity, ToolRouteRequest request) {
        entity.setToolName(request.toolName());
        entity.setUpstreamUrl(request.upstreamUrl());
        entity.setRiskLevel(request.riskLevel());
        entity.setEnabled(request.enabled() == null || request.enabled());
    }

    private static int initWeight(int weight) {
        if (weight < 1) {
            throw ControlPlaneException.badRequest("INVALID_WEIGHT", "weight must be at least 1");
        }
        return weight;
    }

    private static void requireHttpUrl(String field, String value) {
        if (value == null || value.isBlank()) {
            throw ControlPlaneException.badRequest("INVALID_URL", field + " is required");
        }
        validateUrl(field, value, false);
    }

    private static void optionalHttpUrl(String field, String value) {
        if (value != null && !value.isBlank()) {
            validateUrl(field, value, false);
        }
    }

    private static void optionalWsUrl(String field, String value) {
        if (value != null && !value.isBlank()) {
            validateUrl(field, value, true);
        }
    }

    private static void validateUrl(String field, String value, boolean websocket) {
        try {
            URI uri = URI.create(value.trim());
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase();
            boolean valid = websocket ? (scheme.equals("ws") || scheme.equals("wss"))
                    : (scheme.equals("http") || scheme.equals("https"));
            if (!valid || uri.getHost() == null) {
                throw new IllegalArgumentException();
            }
        } catch (IllegalArgumentException ex) {
            throw ControlPlaneException.badRequest("INVALID_URL",
                    field + " must be an absolute " + (websocket ? "ws/wss" : "http/https") + " URL");
        }
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
