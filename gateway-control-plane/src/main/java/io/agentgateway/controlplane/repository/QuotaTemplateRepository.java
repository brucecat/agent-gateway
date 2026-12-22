package io.agentgateway.controlplane.repository;

import io.agentgateway.controlplane.domain.QuotaTemplateEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface QuotaTemplateRepository extends JpaRepository<QuotaTemplateEntity, Long> {

    Optional<QuotaTemplateEntity> findByName(String name);

    boolean existsByName(String name);

    List<QuotaTemplateEntity> findAllByOrderByNameAsc();
}
