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
@Table(name = "tenant_permission", uniqueConstraints = {
        @UniqueConstraint(name = "uk_tenant_permission", columnNames = {"tenant_id", "resource_type", "resource_id"})
})
@Getter
@Setter
@NoArgsConstructor
public class TenantPermissionEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "tenant_id", nullable = false, length = 64)
    private String tenantId;

    @Enumerated(EnumType.STRING)
    @Column(name = "resource_type", nullable = false, length = 20)
    private ResourceType resourceType;

    @Column(name = "resource_id", nullable = false, length = 100)
    private String resourceId;

    public TenantPermissionEntity(String tenantId, ResourceType resourceType, String resourceId) {
        this.tenantId = tenantId;
        this.resourceType = resourceType;
        this.resourceId = resourceId;
    }
}
