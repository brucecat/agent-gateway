package io.agentgateway.controlplane.repository;

import io.agentgateway.controlplane.domain.ModelRouteEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ModelRouteRepository extends JpaRepository<ModelRouteEntity, Long> {

    List<ModelRouteEntity> findAllByOrderByIdAsc();
}
