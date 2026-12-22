package io.agentgateway.controlplane.repository;

import io.agentgateway.controlplane.domain.ApiKeyEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ApiKeyRepository extends JpaRepository<ApiKeyEntity, Long> {

    Optional<ApiKeyEntity> findByAccessKeyHash(String accessKeyHash);

    List<ApiKeyEntity> findByTenantIdOrderByIdDesc(String tenantId);
}
