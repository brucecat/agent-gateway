package io.agentgateway.controlplane.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

@Entity
@Table(name = "agent_route")
@Getter
@Setter
@NoArgsConstructor
public class AgentRouteEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "tenant_id", length = 64)
    private String tenantId;

    @Column(name = "agent_id", nullable = false, length = 100)
    private String agentId;

    @Column(name = "upstream_url", nullable = false, length = 1000)
    private String upstreamUrl;

    @Column(name = "stream_url", length = 1000)
    private String streamUrl;

    @Column(name = "fallback_url", length = 1000)
    private String fallbackUrl;

    @Column(name = "fallback_stream_url", length = 1000)
    private String fallbackStreamUrl;

    @Column(name = "ws_url", length = 1000)
    private String wsUrl;

    @Column(name = "fallback_ws_url", length = 1000)
    private String fallbackWsUrl;

    @Column(name = "weight", nullable = false)
    private int weight = 100;

    @Column(name = "enabled", nullable = false)
    private boolean enabled = true;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    void prePersist() {
        Instant now = Instant.now();
        if (createdAt == null) {
            createdAt = now;
        }
        updatedAt = now;
    }

    @PreUpdate
    void preUpdate() {
        updatedAt = Instant.now();
    }
}
