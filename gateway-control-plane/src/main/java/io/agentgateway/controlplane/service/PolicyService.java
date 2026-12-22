package io.agentgateway.controlplane.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.agentgateway.common.model.PolicyConfig;
import io.agentgateway.controlplane.domain.GatewayPolicyEntity;
import io.agentgateway.controlplane.domain.PolicyScope;
import io.agentgateway.controlplane.domain.QuotaTemplateEntity;
import io.agentgateway.controlplane.domain.TenantEntity;
import io.agentgateway.controlplane.repository.GatewayPolicyRepository;
import io.agentgateway.controlplane.repository.QuotaTemplateRepository;
import io.agentgateway.controlplane.repository.TenantRepository;
import io.agentgateway.controlplane.support.ControlPlaneException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Iterator;
import java.util.Map;

@Slf4j
@Service
@RequiredArgsConstructor
public class PolicyService {

    private static final String GLOBAL_KEY = "global";
    private static final String TENANT_PREFIX = "tenant:";

    private final GatewayPolicyRepository policyRepository;
    private final QuotaTemplateRepository quotaTemplateRepository;
    private final TenantRepository tenantRepository;
    private final ObjectMapper objectMapper;

    @Transactional
    public PolicyConfig ensureGlobalPolicy() {
        GatewayPolicyEntity entity = policyRepository.findByPolicyKey(GLOBAL_KEY).orElse(null);
        if (entity == null) {
            PolicyConfig defaults = new PolicyConfig();
            entity = new GatewayPolicyEntity();
            entity.setPolicyKey(GLOBAL_KEY);
            entity.setScope(PolicyScope.GLOBAL);
            entity.setConfigJson(write(defaults));
            entity = policyRepository.save(entity);
        }
        return readPolicy(entity);
    }

    @Transactional
    public PolicyConfig getGlobalPolicy() {
        GatewayPolicyEntity entity = policyRepository.findByPolicyKey(GLOBAL_KEY)
                .orElseThrow(() -> new IllegalStateException("Global policy has not been initialized"));
        return readPolicy(entity);
    }

    @Transactional
    public PolicyConfig saveGlobalPolicy(PolicyConfig policy) {
        policy.validate();
        GatewayPolicyEntity entity = policyRepository.findByPolicyKey(GLOBAL_KEY).orElseGet(() -> {
            GatewayPolicyEntity created = new GatewayPolicyEntity();
            created.setPolicyKey(GLOBAL_KEY);
            created.setScope(PolicyScope.GLOBAL);
            return created;
        });
        entity.setConfigJson(write(policy));
        policyRepository.save(entity);
        return policy;
    }

    @Transactional
    public JsonNode getTenantOverride(String tenantId) {
        return policyRepository.findByPolicyKey(TENANT_PREFIX + tenantId)
                .map(entity -> {
                    try {
                        return objectMapper.readTree(entity.getConfigJson());
                    } catch (JsonProcessingException ex) {
                        throw new IllegalStateException("Invalid tenant policy JSON for " + tenantId, ex);
                    }
                })
                .orElse(null);
    }

    @Transactional
    public PolicyConfig resolveEffectivePolicy(TenantEntity tenant) {
        PolicyConfig effective = getGlobalPolicy().copy();
        applyQuotaTemplate(effective, tenant.getQuotaTemplateId());
        JsonNode override = getTenantOverride(tenant.getTenantId());
        applyPatch(effective, override);
        effective.validate();
        return effective;
    }

    @Transactional
    public void saveTenantOverride(String tenantId, JsonNode patch) {
        TenantEntity tenant = tenantRepository.findByTenantId(tenantId)
                .orElseThrow(() -> ControlPlaneException.notFound("TENANT_NOT_FOUND", "Tenant not found: " + tenantId));
        if (patch == null || patch.isNull()) {
            deleteOverride(tenantId);
            return;
        }
        if (!patch.isObject()) {
            throw ControlPlaneException.badRequest("INVALID_POLICY", "Policy override must be a JSON object");
        }
        Iterator<Map.Entry<String, JsonNode>> fields = patch.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> field = fields.next();
            if (!PolicyConfig.TENANT_OVERRIDABLE_FIELDS.contains(field.getKey())) {
                throw ControlPlaneException.badRequest("INVALID_POLICY_FIELD",
                        "Field is not overridable by a tenant: " + field.getKey());
            }
            if (field.getValue().isNull()) {
                throw ControlPlaneException.badRequest("INVALID_POLICY", "Policy field cannot be null: " + field.getKey());
            }
        }
        // Validate against the base effective policy (global + quota template) with this new overlay.
        PolicyConfig validationBase = getGlobalPolicy().copy();
        applyQuotaTemplate(validationBase, tenant.getQuotaTemplateId());
        applyPatch(validationBase, patch);
        validationBase.validate();

        if (patch.isEmpty()) {
            deleteOverride(tenantId);
            return;
        }
        GatewayPolicyEntity entity = policyRepository.findByPolicyKey(TENANT_PREFIX + tenantId)
                .orElseGet(() -> {
                    GatewayPolicyEntity created = new GatewayPolicyEntity();
                    created.setPolicyKey(TENANT_PREFIX + tenantId);
                    created.setScope(PolicyScope.TENANT);
                    created.setTenantId(tenantId);
                    return created;
                });
        entity.setConfigJson(write(patch));
        policyRepository.save(entity);
    }

    @Transactional
    public void deleteOverride(String tenantId) {
        policyRepository.findByPolicyKey(TENANT_PREFIX + tenantId).ifPresent(policyRepository::delete);
    }

    private void applyQuotaTemplate(PolicyConfig policy, Long quotaTemplateId) {
        if (quotaTemplateId == null) {
            return;
        }
        QuotaTemplateEntity template = quotaTemplateRepository.findById(quotaTemplateId).orElse(null);
        if (template == null) {
            log.warn("Tenant references missing quota template {}", quotaTemplateId);
            return;
        }
        policy.setQpsLimit(template.getQpsLimit());
        policy.setDailyRequestLimit(template.getDailyRequestLimit());
        policy.setDailyTokenLimit(template.getDailyTokenLimit());
        policy.setMaxSseConnections(template.getMaxSseConnections());
    }

    private void applyPatch(PolicyConfig target, JsonNode patch) {
        if (patch == null || patch.isNull()) {
            return;
        }
        try {
            objectMapper.readerForUpdating(target).readValue(patch);
        } catch (Exception ex) {
            throw ControlPlaneException.badRequest("INVALID_POLICY", "Invalid policy JSON: " + ex.getMessage());
        }
    }

    private PolicyConfig readPolicy(GatewayPolicyEntity entity) {
        try {
            PolicyConfig policy = objectMapper.readValue(entity.getConfigJson(), PolicyConfig.class);
            policy.validate();
            return policy;
        } catch (JsonProcessingException | IllegalArgumentException ex) {
            throw new IllegalStateException("Invalid policy stored for " + entity.getPolicyKey(), ex);
        }
    }

    private String write(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Cannot serialize policy", ex);
        }
    }
}
