package io.agentgateway.controlplane.service;

import io.agentgateway.controlplane.domain.AuditLogEntity;
import io.agentgateway.controlplane.repository.AuditLogRepository;
import io.agentgateway.controlplane.support.TraceContext;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

@Service
@RequiredArgsConstructor
public class AuditService {

    private final AuditLogRepository auditLogRepository;

    public void record(String tenantId, String actor, String action, String resourceType, String resourceId,
                       String detail) {
        AuditLogEntity entity = new AuditLogEntity();
        entity.setTenantId(tenantId);
        entity.setActor(actor == null || actor.isBlank() ? "admin" : actor);
        entity.setAction(action);
        entity.setResourceType(resourceType);
        entity.setResourceId(resourceId);
        entity.setDetail(detail != null && detail.length() > 4000 ? detail.substring(0, 4000) : detail);
        entity.setTraceId(TraceContext.currentTraceId());
        entity.setCreatedAt(Instant.now());
        auditLogRepository.save(entity);
    }

    @Transactional(readOnly = true)
    public List<AuditLogEntity> recent(String tenantId, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 200));
        PageRequest page = PageRequest.of(0, safeLimit);
        if (tenantId == null || tenantId.isBlank()) {
            return auditLogRepository.findAllByOrderByIdDesc(page);
        }
        return auditLogRepository.findByTenantIdOrderByIdDesc(tenantId, page);
    }
}
