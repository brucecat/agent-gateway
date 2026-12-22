package io.agentgateway.controlplane.api;

import io.agentgateway.common.model.GatewaySnapshot;
import io.agentgateway.controlplane.api.dto.PublishResponse;
import io.agentgateway.controlplane.domain.AuditLogEntity;
import io.agentgateway.controlplane.service.AuditService;
import io.agentgateway.controlplane.service.SnapshotService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/admin/v1")
@RequiredArgsConstructor
public class AdminOpsController {

    private final AuditService auditService;
    private final SnapshotService snapshotService;

    @GetMapping("/audit")
    public List<AuditLogEntity> audit(@RequestParam(value = "tenant_id", required = false) String tenantId,
                                      @RequestParam(value = "limit", defaultValue = "50") int limit) {
        return auditService.recent(tenantId, limit);
    }

    @PostMapping("/config/publish")
    public PublishResponse publish(
            @RequestHeader(value = "X-Admin-Actor", required = false, defaultValue = "admin") String actor) {
        PublishResponse response = snapshotService.publish();
        auditService.record(null, actor, "CONFIG_PUBLISH", "config", String.valueOf(response.version()),
                "Published configuration snapshot");
        return response;
    }

    @GetMapping("/config/current")
    public GatewaySnapshot currentConfig() {
        return snapshotService.current();
    }
}
