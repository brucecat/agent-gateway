package io.agentgateway.controlplane.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Table(name = "api_key_scope", uniqueConstraints = {
        @UniqueConstraint(name = "uk_api_key_scope", columnNames = {"api_key_id", "resource_type", "resource_id"})
})
@Getter
@Setter
@NoArgsConstructor
public class ApiKeyScopeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "api_key_id", nullable = false)
    private Long apiKeyId;

    @Enumerated(EnumType.STRING)
    @Column(name = "resource_type", nullable = false, length = 20)
    private ResourceType resourceType;

    @Column(name = "resource_id", nullable = false, length = 100)
    private String resourceId;

    public ApiKeyScopeEntity(Long apiKeyId, ResourceType resourceType, String resourceId) {
        this.apiKeyId = apiKeyId;
        this.resourceType = resourceType;
        this.resourceId = resourceId;
    }
}
