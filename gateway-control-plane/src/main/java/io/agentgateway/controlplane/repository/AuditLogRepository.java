package io.agentgateway.controlplane.repository;

import io.agentgateway.controlplane.domain.AuditLogEntity;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface AuditLogRepository extends JpaRepository<AuditLogEntity, Long> {

    List<AuditLogEntity> findAllByOrderByIdDesc(Pageable pageable);

    List<AuditLogEntity> findByTenantIdOrderByIdDesc(String tenantId, Pageable pageable);
}
