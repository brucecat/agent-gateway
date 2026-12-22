package io.agentgateway.controlplane.repository;

import io.agentgateway.controlplane.domain.TenantEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface TenantRepository extends JpaRepository<TenantEntity, Long> {

    Optional<TenantEntity> findByTenantId(String tenantId);

    boolean existsByTenantId(String tenantId);

    boolean existsByQuotaTemplateId(Long quotaTemplateId);

    List<TenantEntity> findAllByOrderByTenantIdAsc();
}
