package io.agentgateway.controlplane.repository;

import io.agentgateway.controlplane.domain.AgentToolGrantEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface AgentToolGrantRepository extends JpaRepository<AgentToolGrantEntity, Long> {

    List<AgentToolGrantEntity> findAllByOrderByTenantIdAscAgentIdAscToolNameAsc();

    List<AgentToolGrantEntity> findByTenantIdOrderByAgentIdAscToolNameAsc(String tenantId);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from AgentToolGrantEntity g where g.tenantId = :tenantId")
    void deleteByTenantId(@Param("tenantId") String tenantId);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from AgentToolGrantEntity g where g.toolName = :toolName")
    void deleteByToolName(@Param("toolName") String toolName);
}
