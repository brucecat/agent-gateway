package io.agentgateway.dataplane.policy;

import io.agentgateway.common.GatewayErrorCodes;
import io.agentgateway.dataplane.auth.AuthContext;
import io.agentgateway.dataplane.support.GatewayException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.util.Set;

@Service
public class PermissionService {

    public void requireAgent(AuthContext auth, String agentId) {
        if (!contains(auth.tenant().allowedAgents(), agentId)) {
            throw forbidden(GatewayErrorCodes.AGENT_NOT_ALLOWED, "Agent is not allowed for this tenant");
        }
        if (!scopeAllows(auth.scopedAgents(), agentId)) {
            throw forbidden(GatewayErrorCodes.KEY_SCOPE_DENIED, "Access key scope does not allow this agent");
        }
    }

    public void requireModel(AuthContext auth, String model) {
        if (!contains(auth.tenant().allowedModels(), model)) {
            throw forbidden(GatewayErrorCodes.MODEL_NOT_ALLOWED, "Model is not allowed for this tenant");
        }
        if (!scopeAllows(auth.scopedModels(), model)) {
            throw forbidden(GatewayErrorCodes.KEY_SCOPE_DENIED, "Access key scope does not allow this model");
        }
    }

    public boolean isModelAllowed(AuthContext auth, String model) {
        return contains(auth.tenant().allowedModels(), model) && scopeAllows(auth.scopedModels(), model);
    }

    public void requireTool(AuthContext auth, String agentId, String toolName) {
        if (!contains(auth.tenant().allowedTools(), toolName)) {
            throw forbidden(GatewayErrorCodes.TOOL_NOT_ALLOWED, "Tool is not allowed for this tenant");
        }
        if (!scopeAllows(auth.scopedTools(), toolName)) {
            throw forbidden(GatewayErrorCodes.KEY_SCOPE_DENIED, "Access key scope does not allow this tool");
        }
        Set<String> agentTools = auth.tenant().agentAllowedTools() == null ? null
                : auth.tenant().agentAllowedTools().get(agentId);
        if (agentTools == null || !agentTools.contains(toolName)) {
            throw forbidden(GatewayErrorCodes.TOOL_NOT_ALLOWED_FOR_AGENT,
                    "Agent is not granted permission to call this tool");
        }
    }

    private static boolean contains(Set<String> set, String value) {
        return set != null && set.contains(value);
    }

    private static boolean scopeAllows(Set<String> scopes, String value) {
        return scopes == null || scopes.isEmpty() || scopes.contains(value);
    }

    private static GatewayException forbidden(String code, String message) {
        return new GatewayException(HttpStatus.FORBIDDEN, code, message);
    }
}
