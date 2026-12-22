package io.agentgateway.controlplane.repository;

import io.agentgateway.controlplane.domain.ToolRouteEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ToolRouteRepository extends JpaRepository<ToolRouteEntity, Long> {

    List<ToolRouteEntity> findAllByOrderByIdAsc();
}
