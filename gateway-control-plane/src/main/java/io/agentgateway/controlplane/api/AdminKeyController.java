package io.agentgateway.controlplane.api;

import io.agentgateway.controlplane.api.dto.KeyCreateRequest;
import io.agentgateway.controlplane.api.dto.KeyCreatedResponse;
import io.agentgateway.controlplane.api.dto.KeyResponse;
import io.agentgateway.controlplane.api.dto.RotateKeyRequest;
import io.agentgateway.controlplane.service.ApiKeyService;
import io.agentgateway.controlplane.service.SnapshotService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/admin/v1")
@RequiredArgsConstructor
public class AdminKeyController {

    private final ApiKeyService apiKeyService;
    private final SnapshotService snapshotService;

    @GetMapping("/tenants/{tenantId}/keys")
    public List<KeyResponse> listKeys(@PathVariable String tenantId) {
        return apiKeyService.list(tenantId);
    }

    @PostMapping("/tenants/{tenantId}/keys")
    public ResponseEntity<KeyCreatedResponse> createKey(
            @PathVariable String tenantId,
            @Valid @RequestBody KeyCreateRequest request,
            @RequestHeader(value = "X-Admin-Actor", required = false, defaultValue = "admin") String actor) {
        KeyCreatedResponse response = apiKeyService.create(tenantId, request, actor);
        snapshotService.publish();
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @PostMapping("/keys/{keyId}/rotate")
    public KeyCreatedResponse rotateKey(
            @PathVariable Long keyId,
            @Valid @RequestBody RotateKeyRequest request,
            @RequestHeader(value = "X-Admin-Actor", required = false, defaultValue = "admin") String actor) {
        KeyCreatedResponse response = apiKeyService.rotate(keyId, request, actor);
        snapshotService.publish();
        return response;
    }

    @PostMapping("/keys/{keyId}/disable")
    public KeyResponse disableKey(
            @PathVariable Long keyId,
            @RequestHeader(value = "X-Admin-Actor", required = false, defaultValue = "admin") String actor) {
        KeyResponse response = apiKeyService.disable(keyId, actor);
        snapshotService.publish();
        return response;
    }

    @PostMapping("/keys/{keyId}/enable")
    public KeyResponse enableKey(
            @PathVariable Long keyId,
            @RequestHeader(value = "X-Admin-Actor", required = false, defaultValue = "admin") String actor) {
        KeyResponse response = apiKeyService.enable(keyId, actor);
        snapshotService.publish();
        return response;
    }

    @PostMapping("/keys/{keyId}/revoke")
    public KeyResponse revokeKey(
            @PathVariable Long keyId,
            @RequestHeader(value = "X-Admin-Actor", required = false, defaultValue = "admin") String actor) {
        KeyResponse response = apiKeyService.revoke(keyId, actor);
        snapshotService.publish();
        return response;
    }
}
