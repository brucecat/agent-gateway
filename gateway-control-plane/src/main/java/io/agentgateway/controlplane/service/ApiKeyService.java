package io.agentgateway.controlplane.service;

import io.agentgateway.common.GatewayErrorCodes;
import io.agentgateway.common.model.AuthIntrospection;
import io.agentgateway.common.model.KeyStatus;
import io.agentgateway.common.model.TenantStatus;
import io.agentgateway.controlplane.api.dto.KeyCreateRequest;
import io.agentgateway.controlplane.api.dto.KeyCreatedResponse;
import io.agentgateway.controlplane.api.dto.KeyResponse;
import io.agentgateway.controlplane.api.dto.RotateKeyRequest;
import io.agentgateway.controlplane.config.GatewayControlPlaneProperties;
import io.agentgateway.controlplane.domain.ApiKeyEntity;
import io.agentgateway.controlplane.domain.ApiKeyScopeEntity;
import io.agentgateway.controlplane.domain.ResourceType;
import io.agentgateway.controlplane.domain.TenantEntity;
import io.agentgateway.controlplane.repository.ApiKeyRepository;
import io.agentgateway.controlplane.repository.ApiKeyScopeRepository;
import io.agentgateway.controlplane.repository.TenantRepository;
import io.agentgateway.controlplane.support.ApiKeyGenerator;
import io.agentgateway.controlplane.support.ControlPlaneException;
import io.agentgateway.controlplane.support.Hashing;
import io.agentgateway.controlplane.support.Names;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

@Slf4j
@Service
@RequiredArgsConstructor
public class ApiKeyService {

    private static final Pattern IP_ENTRY = Pattern.compile("[0-9a-fA-F:.]+(/\\d{1,3})?");
    private static final String WARNING =
            "Store the access key and secret key now. The secret is hashed at rest and will not be shown again.";

    private final ApiKeyRepository apiKeyRepository;
    private final ApiKeyScopeRepository scopeRepository;
    private final TenantRepository tenantRepository;
    private final GatewayControlPlaneProperties properties;
    private final ObjectProvider<StringRedisTemplate> redisTemplateProvider;
    private final AuditService auditService;

    @Transactional
    public KeyCreatedResponse create(String tenantId, KeyCreateRequest request, String actor) {
        ApiKeyGenerator.KeyMaterial material = ApiKeyGenerator.generate();
        return createWithMaterial(tenantId, request.name(), material.accessKey(), material.secretKey(),
                request.expiresAt(), request.ipWhitelist(), request.allowedAgents(), request.allowedTools(),
                request.allowedModels(), null, actor);
    }

    @Transactional
    public KeyCreatedResponse createWithMaterial(String tenantId, String name, String accessKey, String secretKey,
                                                 Instant expiresAt, List<String> ipWhitelist, List<String> allowedAgents,
                                                 List<String> allowedTools, List<String> allowedModels,
                                                 Long rotatedFromId, String actor) {
        TenantEntity tenant = tenantRepository.findByTenantId(tenantId)
                .orElseThrow(() -> ControlPlaneException.notFound("TENANT_NOT_FOUND", "Tenant not found: " + tenantId));
        if (name == null || name.isBlank()) {
            throw ControlPlaneException.badRequest("INVALID_KEY_NAME", "Key name is required");
        }
        if (accessKey == null || accessKey.length() < 8 || accessKey.length() > 256
                || secretKey == null || secretKey.length() < 8 || secretKey.length() > 512) {
            throw ControlPlaneException.badRequest("INVALID_KEY", "Generated key material is invalid");
        }
        if (expiresAt != null && !expiresAt.isAfter(Instant.now())) {
            throw ControlPlaneException.badRequest("INVALID_EXPIRY", "expires_at must be in the future");
        }
        String accessKeyHash = Hashing.sha256Hex(accessKey);
        if (apiKeyRepository.findByAccessKeyHash(accessKeyHash).isPresent()) {
            throw ControlPlaneException.conflict("KEY_EXISTS", "Access key already exists");
        }
        Set<String> agents = sanitizeScopes("allowed_agents", allowedAgents, false);
        Set<String> tools = sanitizeScopes("allowed_tools", allowedTools, false);
        Set<String> models = sanitizeScopes("allowed_models", allowedModels, true);
        List<String> ips = sanitizeIpWhitelist(ipWhitelist);

        ApiKeyEntity key = new ApiKeyEntity();
        key.setTenantId(tenant.getTenantId());
        key.setName(name.trim());
        key.setKeyPrefix(accessKey.substring(0, Math.min(10, accessKey.length())));
        key.setAccessKeyHash(accessKeyHash);
        key.setSecretHash(Hashing.sha256Hex(secretKey));
        key.setStatus(KeyStatus.ACTIVE);
        key.setExpiresAt(expiresAt);
        key.setIpWhitelist(ips.isEmpty() ? null : String.join(",", ips));
        key.setRotatedFromId(rotatedFromId);
        key = apiKeyRepository.save(key);
        saveScopes(key.getId(), agents, tools, models);
        auditService.record(tenantId, actor, "API_KEY_CREATE", "api_key", String.valueOf(key.getId()),
                "Created key prefix " + key.getKeyPrefix());
        return new KeyCreatedResponse(toResponse(key), accessKey, secretKey, WARNING);
    }

    @Transactional(readOnly = true)
    public List<KeyResponse> list(String tenantId) {
        if (!tenantRepository.existsByTenantId(tenantId)) {
            throw ControlPlaneException.notFound("TENANT_NOT_FOUND", "Tenant not found: " + tenantId);
        }
        return apiKeyRepository.findByTenantIdOrderByIdDesc(tenantId).stream().map(this::toResponse).toList();
    }

    @Transactional
    public KeyCreatedResponse rotate(Long keyId, RotateKeyRequest request, String actor) {
        ApiKeyEntity old = requireKey(keyId);
        if (old.getStatus() != KeyStatus.ACTIVE || isExpired(old, Instant.now())) {
            throw ControlPlaneException.conflict("KEY_NOT_ACTIVE", "Only an active, unexpired key can be rotated");
        }
        List<String> agents = scopesOf(old.getId(), ResourceType.AGENT);
        List<String> tools = scopesOf(old.getId(), ResourceType.TOOL);
        List<String> models = scopesOf(old.getId(), ResourceType.MODEL);
        String newName = request.name() == null || request.name().isBlank() ? old.getName() + " rotated" : request.name();
        ApiKeyGenerator.KeyMaterial material = ApiKeyGenerator.generate();
        KeyCreatedResponse created = createWithMaterial(old.getTenantId(), newName, material.accessKey(),
                material.secretKey(), old.getExpiresAt(), parseIpWhitelist(old), agents, tools, models, old.getId(), actor);

        Instant now = Instant.now();
        if (request.graceSeconds() > 0) {
            Instant graceEnd = now.plusSeconds(request.graceSeconds());
            if (old.getExpiresAt() == null || old.getExpiresAt().isAfter(graceEnd)) {
                old.setExpiresAt(graceEnd);
            }
        } else {
            old.setStatus(KeyStatus.DISABLED);
            old.setRevokedAt(now);
        }
        apiKeyRepository.save(old);
        invalidateCache(old);
        auditService.record(old.getTenantId(), actor, "API_KEY_ROTATE", "api_key", String.valueOf(old.getId()),
                "Rotated to key " + created.key().id() + " with grace " + request.graceSeconds() + "s");
        return created;
    }

    @Transactional
    public KeyResponse disable(Long keyId, String actor) {
        ApiKeyEntity key = requireKey(keyId);
        if (key.getStatus() == KeyStatus.REVOKED) {
            throw ControlPlaneException.conflict("KEY_REVOKED", "A revoked key cannot be disabled");
        }
        if (key.getStatus() != KeyStatus.DISABLED) {
            key.setStatus(KeyStatus.DISABLED);
            apiKeyRepository.save(key);
            invalidateCache(key);
            auditService.record(key.getTenantId(), actor, "API_KEY_DISABLE", "api_key", String.valueOf(keyId),
                    "Disabled key prefix " + key.getKeyPrefix());
        }
        return toResponse(key);
    }

    @Transactional
    public KeyResponse enable(Long keyId, String actor) {
        ApiKeyEntity key = requireKey(keyId);
        if (key.getStatus() == KeyStatus.REVOKED) {
            throw ControlPlaneException.conflict("KEY_REVOKED", "A revoked key cannot be re-enabled");
        }
        if (isExpired(key, Instant.now())) {
            throw ControlPlaneException.conflict("KEY_EXPIRED", "An expired key cannot be re-enabled");
        }
        if (key.getStatus() != KeyStatus.ACTIVE) {
            key.setStatus(KeyStatus.ACTIVE);
            apiKeyRepository.save(key);
            invalidateCache(key);
            auditService.record(key.getTenantId(), actor, "API_KEY_ENABLE", "api_key", String.valueOf(keyId),
                    "Enabled key prefix " + key.getKeyPrefix());
        }
        return toResponse(key);
    }

    @Transactional
    public KeyResponse revoke(Long keyId, String actor) {
        ApiKeyEntity key = requireKey(keyId);
        if (key.getStatus() != KeyStatus.REVOKED) {
            key.setStatus(KeyStatus.REVOKED);
            key.setRevokedAt(Instant.now());
            apiKeyRepository.save(key);
            invalidateCache(key);
            auditService.record(key.getTenantId(), actor, "API_KEY_REVOKE", "api_key", String.valueOf(keyId),
                    "Revoked key prefix " + key.getKeyPrefix());
        }
        return toResponse(key);
    }

    /**
     * Validates an access key for the data plane. Invalid, expired, disabled and
     * revoked keys are returned as structured results and are not cached by the
     * data plane. Last-used updates are throttled to at most once per minute.
     */
    @Transactional
    public AuthIntrospection introspect(String accessKey) {
        Instant now = Instant.now();
        if (accessKey == null || accessKey.isBlank() || accessKey.length() > 512) {
            return invalid(GatewayErrorCodes.INVALID_KEY, "Access key is missing or malformed");
        }
        ApiKeyEntity key = apiKeyRepository.findByAccessKeyHash(Hashing.sha256Hex(accessKey)).orElse(null);
        if (key == null) {
            return invalid(GatewayErrorCodes.INVALID_KEY, "Access key is not recognized");
        }
        if (key.getStatus() == KeyStatus.DISABLED) {
            return invalid(GatewayErrorCodes.KEY_DISABLED, "Access key is disabled");
        }
        if (key.getStatus() == KeyStatus.REVOKED) {
            return invalid(GatewayErrorCodes.KEY_REVOKED, "Access key has been revoked");
        }
        if (isExpired(key, now)) {
            return invalid(GatewayErrorCodes.KEY_EXPIRED, "Access key has expired");
        }
        TenantEntity tenant = tenantRepository.findByTenantId(key.getTenantId()).orElse(null);
        if (tenant == null || tenant.getStatus() != TenantStatus.ACTIVE) {
            return invalid(GatewayErrorCodes.TENANT_DISABLED, "Tenant is disabled or missing");
        }
        if (key.getLastUsedAt() == null || Duration.between(key.getLastUsedAt(), now).toSeconds() >= 60) {
            key.setLastUsedAt(now);
            apiKeyRepository.save(key);
        }
        List<String> agents = scopesOf(key.getId(), ResourceType.AGENT);
        List<String> tools = scopesOf(key.getId(), ResourceType.TOOL);
        List<String> models = scopesOf(key.getId(), ResourceType.MODEL);
        return new AuthIntrospection(true, null, null, tenant.getTenantId(), tenant.getTenantName(),
                tenant.getStatus(), key.getId(), key.getName(), key.getKeyPrefix(), agents, tools, models,
                key.getExpiresAt(), parseIpWhitelist(key), now);
    }

    public KeyResponse toResponse(ApiKeyEntity key) {
        List<String> agents = scopesOf(key.getId(), ResourceType.AGENT);
        List<String> tools = scopesOf(key.getId(), ResourceType.TOOL);
        List<String> models = scopesOf(key.getId(), ResourceType.MODEL);
        return new KeyResponse(key.getId(), key.getTenantId(), key.getName(), key.getKeyPrefix(), key.getStatus(),
                key.getExpiresAt(), parseIpWhitelist(key), agents, tools, models, key.getCreatedAt(),
                key.getLastUsedAt(), key.getRevokedAt(), key.getRotatedFromId());
    }

    private ApiKeyEntity requireKey(Long keyId) {
        return apiKeyRepository.findById(keyId)
                .orElseThrow(() -> ControlPlaneException.notFound("KEY_NOT_FOUND", "API key not found: " + keyId));
    }

    private static boolean isExpired(ApiKeyEntity key, Instant now) {
        return key.getExpiresAt() != null && !key.getExpiresAt().isAfter(now);
    }

    private static AuthIntrospection invalid(String code, String message) {
        return AuthIntrospection.invalid(code, message);
    }

    private void saveScopes(Long keyId, Set<String> agents, Set<String> tools, Set<String> models) {
        for (String agent : agents) {
            scopeRepository.save(new ApiKeyScopeEntity(keyId, ResourceType.AGENT, agent));
        }
        for (String tool : tools) {
            scopeRepository.save(new ApiKeyScopeEntity(keyId, ResourceType.TOOL, tool));
        }
        for (String model : models) {
            scopeRepository.save(new ApiKeyScopeEntity(keyId, ResourceType.MODEL, model));
        }
    }

    private List<String> scopesOf(Long keyId, ResourceType type) {
        return scopeRepository.findByApiKeyIdOrderByResourceTypeAscResourceIdAsc(keyId).stream()
                .filter(scope -> scope.getResourceType() == type)
                .map(ApiKeyScopeEntity::getResourceId)
                .sorted()
                .toList();
    }

    private Set<String> sanitizeScopes(String field, List<String> values, boolean modelNames) {
        Set<String> result = new TreeSet<>();
        if (values == null) {
            return result;
        }
        for (String value : values) {
            if (value == null || value.isBlank()) {
                throw ControlPlaneException.badRequest("INVALID_SCOPE", field + " cannot contain blank values");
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

    private List<String> sanitizeIpWhitelist(List<String> values) {
        if (values == null) {
            return List.of();
        }
        Set<String> result = new LinkedHashSet<>();
        for (String value : values) {
            if (value == null || value.isBlank() || !IP_ENTRY.matcher(value.trim()).matches()) {
                throw ControlPlaneException.badRequest("INVALID_IP_WHITELIST",
                        "ip_whitelist entries must be IP addresses or CIDR ranges");
            }
            result.add(value.trim());
        }
        return new ArrayList<>(result);
    }

    private List<String> parseIpWhitelist(ApiKeyEntity key) {
        if (key.getIpWhitelist() == null || key.getIpWhitelist().isBlank()) {
            return List.of();
        }
        return Arrays.stream(key.getIpWhitelist().split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList();
    }

    private void invalidateCache(ApiKeyEntity key) {
        if (!properties.isRedisEnabled()) {
            return;
        }
        StringRedisTemplate template = redisTemplateProvider.getIfAvailable();
        if (template == null) {
            return;
        }
        try {
            template.delete("auth:key:" + key.getAccessKeyHash());
        } catch (RuntimeException ex) {
            log.warn("Could not invalidate auth cache for key {}: {}", key.getId(), ex.getMessage());
        }
    }
}
