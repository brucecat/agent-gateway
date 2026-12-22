package io.agentgateway.controlplane.api;

import com.fasterxml.jackson.databind.JsonNode;
import io.agentgateway.controlplane.api.dto.CreateTenantRequest;
import io.agentgateway.controlplane.api.dto.PermissionUpdateRequest;
import io.agentgateway.controlplane.api.dto.QuotaTemplateRequest;
import io.agentgateway.controlplane.api.dto.QuotaTemplateResponse;
import io.agentgateway.controlplane.api.dto.TenantResponse;
import io.agentgateway.controlplane.api.dto.UpdateTenantRequest;
import io.agentgateway.controlplane.service.AuditService;
import io.agentgateway.controlplane.service.PolicyService;
import io.agentgateway.controlplane.service.QuotaTemplateService;
import io.agentgateway.controlplane.service.SnapshotService;
import io.agentgateway.controlplane.service.TenantService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/admin/v1")
@RequiredArgsConstructor
public class AdminTenantController {

    private final QuotaTemplateService quotaTemplateService;
    private final TenantService tenantService;
    private final PolicyService policyService;
    private final SnapshotService snapshotService;
    private final AuditService auditService;

    @GetMapping("/quota-templates")
    public List<QuotaTemplateResponse> listTemplates() {
        return quotaTemplateService.list();
    }

    @PostMapping("/quota-templates")
    public ResponseEntity<QuotaTemplateResponse> createTemplate(
            @Valid @RequestBody QuotaTemplateRequest request,
            @RequestHeader(value = "X-Admin-Actor", required = false, defaultValue = "admin") String actor) {
        QuotaTemplateResponse response = quotaTemplateService.create(request, actor);
        snapshotService.publish();
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @PutMapping("/quota-templates/{id}")
    public QuotaTemplateResponse updateTemplate(
            @PathVariable Long id,
            @Valid @RequestBody QuotaTemplateRequest request,
            @RequestHeader(value = "X-Admin-Actor", required = false, defaultValue = "admin") String actor) {
        QuotaTemplateResponse response = quotaTemplateService.update(id, request, actor);
        snapshotService.publish();
        return response;
    }

    @DeleteMapping("/quota-templates/{id}")
    public ResponseEntity<Void> deleteTemplate(
            @PathVariable Long id,
            @RequestHeader(value = "X-Admin-Actor", required = false, defaultValue = "admin") String actor) {
        quotaTemplateService.delete(id, actor);
        snapshotService.publish();
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/tenants")
    public List<TenantResponse> listTenants() {
        return tenantService.list();
    }

    @PostMapping("/tenants")
    public ResponseEntity<TenantResponse> createTenant(
            @Valid @RequestBody CreateTenantRequest request,
            @RequestHeader(value = "X-Admin-Actor", required = false, defaultValue = "admin") String actor) {
        TenantResponse response = tenantService.create(request, actor);
        snapshotService.publish();
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @GetMapping("/tenants/{tenantId}")
    public TenantResponse getTenant(@PathVariable String tenantId) {
        return tenantService.get(tenantId);
    }

    @PatchMapping("/tenants/{tenantId}")
    public TenantResponse updateTenant(
            @PathVariable String tenantId,
            @Valid @RequestBody UpdateTenantRequest request,
            @RequestHeader(value = "X-Admin-Actor", required = false, defaultValue = "admin") String actor) {
        TenantResponse response = tenantService.update(tenantId, request, actor);
        snapshotService.publish();
        return response;
    }

    @PutMapping("/tenants/{tenantId}/permissions")
    public TenantResponse replacePermissions(
            @PathVariable String tenantId,
            @Valid @RequestBody PermissionUpdateRequest request,
            @RequestHeader(value = "X-Admin-Actor", required = false, defaultValue = "admin") String actor) {
        TenantResponse response = tenantService.replacePermissions(tenantId, request, actor);
        snapshotService.publish();
        return response;
    }

    @PutMapping("/tenants/{tenantId}/policy")
    public TenantResponse putTenantPolicy(
            @PathVariable String tenantId,
            @RequestBody JsonNode patch,
            @RequestHeader(value = "X-Admin-Actor", required = false, defaultValue = "admin") String actor) {
        policyService.saveTenantOverride(tenantId, patch);
        auditService.record(tenantId, actor, "TENANT_POLICY_UPDATE", "tenant", tenantId,
                "Updated tenant policy override");
        snapshotService.publish();
        return tenantService.get(tenantId);
    }

    @DeleteMapping("/tenants/{tenantId}/policy")
    public TenantResponse deleteTenantPolicy(
            @PathVariable String tenantId,
            @RequestHeader(value = "X-Admin-Actor", required = false, defaultValue = "admin") String actor) {
        policyService.deleteOverride(tenantId);
        auditService.record(tenantId, actor, "TENANT_POLICY_DELETE", "tenant", tenantId,
                "Removed tenant policy override");
        snapshotService.publish();
        return tenantService.get(tenantId);
    }
}
