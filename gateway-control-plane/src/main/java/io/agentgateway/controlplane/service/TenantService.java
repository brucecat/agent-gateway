package io.agentgateway.controlplane.service;

import com.fasterxml.jackson.databind.JsonNode;
import io.agentgateway.common.model.PolicyConfig;
import io.agentgateway.common.model.TenantStatus;
import io.agentgateway.controlplane.api.dto.CreateTenantRequest;
import io.agentgateway.controlplane.api.dto.PermissionUpdateRequest;
import io.agentgateway.controlplane.api.dto.TenantResponse;
import io.agentgateway.controlplane.api.dto.UpdateTenantRequest;
import io.agentgateway.controlplane.domain.AgentToolGrantEntity;
import io.agentgateway.controlplane.domain.QuotaTemplateEntity;
import io.agentgateway.controlplane.domain.ResourceType;
import io.agentgateway.controlplane.domain.TenantEntity;
import io.agentgateway.controlplane.domain.TenantPermissionEntity;
import io.agentgateway.controlplane.repository.AgentToolGrantRepository;
import io.agentgateway.controlplane.repository.QuotaTemplateRepository;
import io.agentgateway.controlplane.repository.TenantPermissionRepository;
import io.agentgateway.controlplane.repository.TenantRepository;
import io.agentgateway.controlplane.support.ControlPlaneException;
import io.agentgateway.controlplane.support.Names;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

@Service
@RequiredArgsConstructor
public class TenantService {

    private final TenantRepository tenantRepository;
    private final QuotaTemplateRepository quotaTemplateRepository;
    private final TenantPermissionRepository permissionRepository;
    private final AgentToolGrantRepository grantRepository;
    private final QuotaTemplateService quotaTemplateService;
    private final PolicyService policyService;
    private final AuditService auditService;

    @Transactional
    public TenantResponse create(CreateTenantRequest request, String actor) {
        Names.requireIdentifier("tenant_id", request.tenantId());
        if (request.tenantId().length() > 64) {
            throw ControlPlaneException.badRequest("INVALID_NAME", "tenant_id must be at most 64 characters");
        }
        if (tenantRepository.existsByTenantId(request.tenantId())) {
            throw ControlPlaneException.conflict("TENANT_EXISTS", "Tenant already exists: " + request.tenantId());
        }
        QuotaTemplateEntity template = quotaTemplateService.requireByName(request.quotaTemplateName());
        TenantEntity tenant = new TenantEntity();
        tenant.setTenantId(request.tenantId());
        tenant.setTenantName(request.tenantName().trim());
        tenant.setContactEmail(request.contactEmail());
        tenant.setStatus(TenantStatus.ACTIVE);
        tenant.setQuotaTemplateId(template.getId());
        tenant = tenantRepository.save(tenant);
        replacePermissionsInternal(tenant.getTenantId(), request.allowedAgents(), request.allowedTools(),
                request.allowedModels(), request.agentAllowedTools());
        auditService.record(tenant.getTenantId(), actor, "TENANT_CREATE", "tenant", tenant.getTenantId(),
                "Created tenant with template " + template.getName());
        return toResponse(tenant);
    }

    @Transactional(readOnly = true)
    public List<TenantResponse> list() {
        return tenantRepository.findAllByOrderByTenantIdAsc().stream().map(this::toResponse).toList();
    }

    @Transactional(readOnly = true)
    public TenantResponse get(String tenantId) {
        return toResponse(require(tenantId));
    }

    @Transactional
    public TenantResponse update(String tenantId, UpdateTenantRequest request, String actor) {
        TenantEntity tenant = require(tenantId);
        if (request.tenantName() != null && !request.tenantName().isBlank()) {
            tenant.setTenantName(request.tenantName().trim());
        }
        if (request.contactEmail() != null) {
            tenant.setContactEmail(request.contactEmail());
        }
        if (request.status() != null) {
            tenant.setStatus(request.status());
        }
        if (request.quotaTemplateName() != null && !request.quotaTemplateName().isBlank()) {
            tenant.setQuotaTemplateId(quotaTemplateService.requireByName(request.quotaTemplateName()).getId());
        }
        tenant = tenantRepository.save(tenant);
        auditService.record(tenantId, actor, "TENANT_UPDATE", "tenant", tenantId,
                "Updated tenant metadata/status/template");
        return toResponse(tenant);
    }

    @Transactional
    public TenantResponse replacePermissions(String tenantId, PermissionUpdateRequest request, String actor) {
        TenantEntity tenant = require(tenantId);
        replacePermissionsInternal(tenantId, request.allowedAgents(), request.allowedTools(),
                request.allowedModels(), request.agentAllowedTools());
        auditService.record(tenantId, actor, "TENANT_PERMISSION_UPDATE", "tenant", tenantId,
                "Replaced tenant permissions and agent tool grants");
        return toResponse(tenant);
    }

    @Transactional(readOnly = true)
    public TenantEntity require(String tenantId) {
        return tenantRepository.findByTenantId(tenantId)
                .orElseThrow(() -> ControlPlaneException.notFound("TENANT_NOT_FOUND", "Tenant not found: " + tenantId));
    }

    @Transactional(readOnly = true)
    public TenantResponse toResponse(TenantEntity tenant) {
        List<TenantPermissionEntity> permissions =
                permissionRepository.findByTenantIdOrderByResourceTypeAscResourceIdAsc(tenant.getTenantId());
        Set<String> agents = new TreeSet<>();
        Set<String> tools = new TreeSet<>();
        Set<String> models = new TreeSet<>();
        for (TenantPermissionEntity permission : permissions) {
            switch (permission.getResourceType()) {
                case AGENT -> agents.add(permission.getResourceId());
                case TOOL -> tools.add(permission.getResourceId());
                case MODEL -> models.add(permission.getResourceId());
            }
        }
        Map<String, Set<String>> grantMap = new TreeMap<>();
        for (AgentToolGrantEntity grant : grantRepository.findByTenantIdOrderByAgentIdAscToolNameAsc(tenant.getTenantId())) {
            grantMap.computeIfAbsent(grant.getAgentId(), key -> new TreeSet<>()).add(grant.getToolName());
        }
        Map<String, List<String>> agentAllowedTools = new LinkedHashMap<>();
        grantMap.forEach((agent, toolSet) -> agentAllowedTools.put(agent, new ArrayList<>(toolSet)));

        String templateName = tenant.getQuotaTemplateId() == null ? null
                : quotaTemplateRepository.findById(tenant.getQuotaTemplateId()).map(QuotaTemplateEntity::getName).orElse(null);
        JsonNode override = policyService.getTenantOverride(tenant.getTenantId());
        PolicyConfig effective = policyService.resolveEffectivePolicy(tenant);
        return new TenantResponse(tenant.getId(), tenant.getTenantId(), tenant.getTenantName(), tenant.getStatus(),
                tenant.getContactEmail(), templateName, new ArrayList<>(agents), new ArrayList<>(tools),
                new ArrayList<>(models), agentAllowedTools, override, effective, tenant.getCreatedAt(),
                tenant.getUpdatedAt());
    }

    private void replacePermissionsInternal(String tenantId, List<String> allowedAgents, List<String> allowedTools,
                                            List<String> allowedModels, Map<String, List<String>> agentAllowedTools) {
        Set<String> agents = sanitize("allowed_agents", allowedAgents, false);
        Set<String> tools = sanitize("allowed_tools", allowedTools, false);
        Set<String> models = sanitize("allowed_models", allowedModels, true);
        Map<String, Set<String>> grants = sanitizeGrants(agentAllowedTools);

        permissionRepository.deleteByTenantId(tenantId);
        grantRepository.deleteByTenantId(tenantId);

        for (String agent : agents) {
            permissionRepository.save(new TenantPermissionEntity(tenantId, ResourceType.AGENT, agent));
        }
        for (String tool : tools) {
            permissionRepository.save(new TenantPermissionEntity(tenantId, ResourceType.TOOL, tool));
        }
        for (String model : models) {
            permissionRepository.save(new TenantPermissionEntity(tenantId, ResourceType.MODEL, model));
        }
        for (Map.Entry<String, Set<String>> entry : grants.entrySet()) {
            for (String tool : entry.getValue()) {
                grantRepository.save(new AgentToolGrantEntity(tenantId, entry.getKey(), tool));
            }
        }
    }

    private Set<String> sanitize(String field, List<String> values, boolean modelNames) {
        Set<String> result = new TreeSet<>();
        if (values == null) {
            return result;
        }
        for (String value : values) {
            if (value == null || value.isBlank()) {
                throw ControlPlaneException.badRequest("INVALID_PERMISSION", field + " cannot contain blank values");
            }
            if (modelNames) {
                Names.requireModelName(value);
            } else {
                Names.requireIdentifier(field, value);
            }
            result.add(value);
        }
        return result;
    }

    private Map<String, Set<String>> sanitizeGrants(Map<String, List<String>> input) {
        Map<String, Set<String>> result = new TreeMap<>();
        if (input == null) {
            return result;
        }
        for (Map.Entry<String, List<String>> entry : input.entrySet()) {
            Names.requireIdentifier("agent_allowed_tools.agent", entry.getKey());
            Set<String> tools = sanitize("agent_allowed_tools.tools", entry.getValue(), false);
            if (!tools.isEmpty()) {
                result.put(entry.getKey(), tools);
            }
        }
        return result;
    }
}
