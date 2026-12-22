package io.agentgateway.controlplane.repository;

import io.agentgateway.controlplane.domain.ApiKeyScopeEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface ApiKeyScopeRepository extends JpaRepository<ApiKeyScopeEntity, Long> {

    List<ApiKeyScopeEntity> findByApiKeyIdOrderByResourceTypeAscResourceIdAsc(Long apiKeyId);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from ApiKeyScopeEntity s where s.apiKeyId = :apiKeyId")
    void deleteByApiKeyId(@Param("apiKeyId") Long apiKeyId);
}
