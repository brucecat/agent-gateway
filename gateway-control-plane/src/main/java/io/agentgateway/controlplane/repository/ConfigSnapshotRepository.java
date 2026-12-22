package io.agentgateway.controlplane.repository;

import io.agentgateway.controlplane.domain.ConfigSnapshotEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface ConfigSnapshotRepository extends JpaRepository<ConfigSnapshotEntity, Long> {

    Optional<ConfigSnapshotEntity> findTopByOrderByVersionDesc();
}
