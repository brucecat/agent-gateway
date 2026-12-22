package io.agentgateway.controlplane.service;

import io.agentgateway.controlplane.api.dto.QuotaTemplateRequest;
import io.agentgateway.controlplane.api.dto.QuotaTemplateResponse;
import io.agentgateway.controlplane.domain.QuotaTemplateEntity;
import io.agentgateway.controlplane.repository.QuotaTemplateRepository;
import io.agentgateway.controlplane.repository.TenantRepository;
import io.agentgateway.controlplane.support.ControlPlaneException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
@RequiredArgsConstructor
public class QuotaTemplateService {

    private final QuotaTemplateRepository quotaTemplateRepository;
    private final TenantRepository tenantRepository;
    private final AuditService auditService;

    @Transactional(readOnly = true)
    public List<QuotaTemplateResponse> list() {
        return quotaTemplateRepository.findAllByOrderByNameAsc().stream().map(QuotaTemplateResponse::from).toList();
    }

    @Transactional
    public QuotaTemplateResponse create(QuotaTemplateRequest request, String actor) {
        validateNumbers(request.qpsLimit(), request.dailyRequestLimit(), request.dailyTokenLimit(),
                request.maxSseConnections());
        if (quotaTemplateRepository.existsByName(request.name())) {
            throw ControlPlaneException.conflict("TEMPLATE_EXISTS", "Quota template already exists: " + request.name());
        }
        QuotaTemplateEntity entity = new QuotaTemplateEntity();
        entity.setName(request.name().trim());
        entity.setDescription(request.description());
        entity.setQpsLimit(request.qpsLimit());
        entity.setDailyRequestLimit(request.dailyRequestLimit());
        entity.setDailyTokenLimit(request.dailyTokenLimit());
        entity.setMaxSseConnections(request.maxSseConnections());
        entity = quotaTemplateRepository.save(entity);
        auditService.record(null, actor, "QUOTA_TEMPLATE_CREATE", "quota_template", entity.getName(),
                "Created quota template");
        return QuotaTemplateResponse.from(entity);
    }

    @Transactional
    public QuotaTemplateResponse update(Long id, QuotaTemplateRequest request, String actor) {
        validateNumbers(request.qpsLimit(), request.dailyRequestLimit(), request.dailyTokenLimit(),
                request.maxSseConnections());
        QuotaTemplateEntity entity = quotaTemplateRepository.findById(id)
                .orElseThrow(() -> ControlPlaneException.notFound("TEMPLATE_NOT_FOUND", "Quota template not found: " + id));
        if (!entity.getName().equals(request.name()) && quotaTemplateRepository.existsByName(request.name())) {
            throw ControlPlaneException.conflict("TEMPLATE_EXISTS", "Quota template already exists: " + request.name());
        }
        entity.setName(request.name().trim());
        entity.setDescription(request.description());
        entity.setQpsLimit(request.qpsLimit());
        entity.setDailyRequestLimit(request.dailyRequestLimit());
        entity.setDailyTokenLimit(request.dailyTokenLimit());
        entity.setMaxSseConnections(request.maxSseConnections());
        entity = quotaTemplateRepository.save(entity);
        auditService.record(null, actor, "QUOTA_TEMPLATE_UPDATE", "quota_template", entity.getName(),
                "Updated quota template");
        return QuotaTemplateResponse.from(entity);
    }

    @Transactional
    public void delete(Long id, String actor) {
        QuotaTemplateEntity entity = quotaTemplateRepository.findById(id)
                .orElseThrow(() -> ControlPlaneException.notFound("TEMPLATE_NOT_FOUND", "Quota template not found: " + id));
        if (tenantRepository.existsByQuotaTemplateId(id)) {
            throw ControlPlaneException.conflict("TEMPLATE_IN_USE", "Quota template is assigned to one or more tenants");
        }
        quotaTemplateRepository.delete(entity);
        auditService.record(null, actor, "QUOTA_TEMPLATE_DELETE", "quota_template", entity.getName(),
                "Deleted quota template");
    }

    @Transactional(readOnly = true)
    public QuotaTemplateEntity requireByName(String name) {
        return quotaTemplateRepository.findByName(name)
                .orElseThrow(() -> ControlPlaneException.notFound("TEMPLATE_NOT_FOUND",
                        "Quota template not found: " + name));
    }

    void validateNumbers(int qps, long dailyRequests, long dailyTokens, int sseConnections) {
        if (qps < 0 || dailyRequests < 0 || dailyTokens < 0 || sseConnections < 0) {
            throw ControlPlaneException.badRequest("INVALID_QUOTA", "Quota values cannot be negative");
        }
    }
}
