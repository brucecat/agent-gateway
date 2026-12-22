package io.agentgateway.controlplane.repository;

import io.agentgateway.controlplane.domain.GatewayPolicyEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface GatewayPolicyRepository extends JpaRepository<GatewayPolicyEntity, Long> {

    Optional<GatewayPolicyEntity> findByPolicyKey(String policyKey);

    void deleteByPolicyKey(String policyKey);
}
