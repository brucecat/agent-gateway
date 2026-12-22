package io.agentgateway.controlplane.api;

import io.agentgateway.common.model.PolicyConfig;
import io.agentgateway.controlplane.service.AuditService;
import io.agentgateway.controlplane.service.PolicyService;
import io.agentgateway.controlplane.service.SnapshotService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/admin/v1/policies")
@RequiredArgsConstructor
public class AdminPolicyController {

    private final PolicyService policyService;
    private final SnapshotService snapshotService;
    private final AuditService auditService;

    @GetMapping("/global")
    public PolicyConfig getGlobalPolicy() {
        return policyService.getGlobalPolicy();
    }

    @PutMapping("/global")
    public PolicyConfig putGlobalPolicy(
            @RequestBody PolicyConfig policy,
            @RequestHeader(value = "X-Admin-Actor", required = false, defaultValue = "admin") String actor) {
        PolicyConfig saved = policyService.saveGlobalPolicy(policy);
        auditService.record(null, actor, "GLOBAL_POLICY_UPDATE", "policy", "global",
                "Updated global gateway policy");
        snapshotService.publish();
        return saved;
    }
}
