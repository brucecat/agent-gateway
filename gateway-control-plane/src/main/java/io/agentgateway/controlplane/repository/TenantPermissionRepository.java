package io.agentgateway.controlplane.repository;

import io.agentgateway.controlplane.domain.TenantPermissionEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface TenantPermissionRepository extends JpaRepository<TenantPermissionEntity, Long> {

    List<TenantPermissionEntity> findByTenantIdOrderByResourceTypeAscResourceIdAsc(String tenantId);

    List<TenantPermissionEntity> findAllByOrderByTenantIdAscResourceTypeAscResourceIdAsc();

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from TenantPermissionEntity p where p.tenantId = :tenantId")
    void deleteByTenantId(@Param("tenantId") String tenantId);
}
