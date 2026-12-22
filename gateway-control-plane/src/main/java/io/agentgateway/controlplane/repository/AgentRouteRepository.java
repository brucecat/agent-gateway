package io.agentgateway.controlplane.repository;

import io.agentgateway.controlplane.domain.AgentRouteEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface AgentRouteRepository extends JpaRepository<AgentRouteEntity, Long> {

    List<AgentRouteEntity> findAllByOrderByIdAsc();
}
