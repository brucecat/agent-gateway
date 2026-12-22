package io.agentgateway.controlplane.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Table(name = "agent_tool_grant", uniqueConstraints = {
        @UniqueConstraint(name = "uk_agent_tool_grant", columnNames = {"tenant_id", "agent_id", "tool_name"})
})
@Getter
@Setter
@NoArgsConstructor
public class AgentToolGrantEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "tenant_id", length = 64)
    private String tenantId;

    @Column(name = "agent_id", nullable = false, length = 100)
    private String agentId;

    @Column(name = "tool_name", nullable = false, length = 100)
    private String toolName;

    public AgentToolGrantEntity(String tenantId, String agentId, String toolName) {
        this.tenantId = tenantId;
        this.agentId = agentId;
        this.toolName = toolName;
    }
}
