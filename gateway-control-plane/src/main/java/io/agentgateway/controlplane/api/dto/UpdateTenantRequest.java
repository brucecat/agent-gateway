package io.agentgateway.controlplane.api.dto;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import io.agentgateway.common.model.TenantStatus;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Size;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record UpdateTenantRequest(
        @Size(max = 200) String tenantName,
        @Email @Size(max = 255) String contactEmail,
        TenantStatus status,
        @Size(max = 100) String quotaTemplateName
) {
}
