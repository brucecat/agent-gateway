package io.agentgateway.controlplane.repository;

import io.agentgateway.controlplane.domain.ConfigStateEntity;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import java.util.Optional;

public interface ConfigStateRepository extends JpaRepository<ConfigStateEntity, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from ConfigStateEntity s where s.id = 1")
    Optional<ConfigStateEntity> findForUpdate();
}
