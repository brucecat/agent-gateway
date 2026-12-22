package io.agentgateway.controlplane.api;

import io.agentgateway.common.model.AuthIntrospection;
import io.agentgateway.common.model.AuthIntrospectionRequest;
import io.agentgateway.common.model.GatewaySnapshot;
import io.agentgateway.controlplane.service.ApiKeyService;
import io.agentgateway.controlplane.service.SnapshotService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/internal/v1")
@RequiredArgsConstructor
public class InternalController {

    private final ApiKeyService apiKeyService;
    private final SnapshotService snapshotService;

    @PostMapping("/auth/introspect")
    public AuthIntrospection introspect(@Valid @RequestBody AuthIntrospectionRequest request) {
        return apiKeyService.introspect(request.accessKey());
    }

    @GetMapping("/config/current")
    public GatewaySnapshot currentConfig() {
        return snapshotService.current();
    }

    @GetMapping("/health")
    public Map<String, String> health() {
        return Map.of("status", "UP");
    }
}
