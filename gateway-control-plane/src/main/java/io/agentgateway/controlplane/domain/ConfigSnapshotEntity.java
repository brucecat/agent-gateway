package io.agentgateway.controlplane.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Lob;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

@Entity
@Table(name = "config_snapshot")
@Getter
@Setter
@NoArgsConstructor
public class ConfigSnapshotEntity {

    @Id
    @Column(name = "version")
    private Long version;

    @Lob
    @Column(name = "payload", nullable = false)
    private String payload;

    @Column(name = "checksum", nullable = false, length = 64)
    private String checksum;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;
}
