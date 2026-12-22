package io.agentgateway.controlplane.api.dto;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import io.agentgateway.controlplane.domain.QuotaTemplateEntity;

import java.time.Instant;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record QuotaTemplateResponse(
        Long id,
        String name,
        String description,
        int qpsLimit,
        long dailyRequestLimit,
        long dailyTokenLimit,
        int maxSseConnections,
        Instant createdAt,
        Instant updatedAt
) {

    public static QuotaTemplateResponse from(QuotaTemplateEntity entity) {
        return new QuotaTemplateResponse(entity.getId(), entity.getName(), entity.getDescription(),
                entity.getQpsLimit(), entity.getDailyRequestLimit(), entity.getDailyTokenLimit(),
                entity.getMaxSseConnections(), entity.getCreatedAt(), entity.getUpdatedAt());
    }
}
