package io.agentgateway.controlplane;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ControlPlaneIntegrationTest {

    private static final String ADMIN = "dev-admin-token";
    private static final String INTERNAL = "dev-internal-token";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void flywayCreatesTheControlPlaneSchema() throws Exception {
        Integer tables = jdbcTemplate.queryForObject(
                "select count(*) from information_schema.tables where table_schema = 'public' "
                        + "and table_name in ('tenant','api_key','agent_route','config_snapshot')", Integer.class);
        assertThat(tables).isEqualTo(4);
        Integer templates = jdbcTemplate.queryForObject("select count(*) from quota_template", Integer.class);
        assertThat(templates).isGreaterThanOrEqualTo(3);
        mockMvc.perform(get("/admin/v1/policies/global")).andExpect(status().isUnauthorized());
    }

    @Test
    void tenantKeyLifecycleAndSecretHashing() throws Exception {
        String tenantId = "t-test-" + shortId();
        createTenant(tenantId);

        MvcResult created = mockMvc.perform(post("/admin/v1/tenants/" + tenantId + "/keys")
                        .header("X-Admin-Token", ADMIN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("name", "integration-key",
                                "allowed_agents", List.of("support-bot"),
                                "allowed_tools", List.of("search_knowledge"),
                                "allowed_models", List.of("gpt-4o-mini")))))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode createdJson = objectMapper.readTree(created.getResponse().getContentAsString());
        String accessKey = createdJson.get("access_key").asText();
        long keyId = createdJson.get("key").get("id").asLong();
        assertThat(accessKey).startsWith("ak_");
        assertThat(createdJson.get("secret_key").asText()).startsWith("sk_");

        mockMvc.perform(post("/internal/v1/auth/introspect")
                        .header("X-Internal-Token", INTERNAL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("access_key", accessKey))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authenticated").value(true))
                .andExpect(jsonPath("$.tenant_id").value(tenantId))
                .andExpect(jsonPath("$.allowed_agents[0]").value("support-bot"));

        mockMvc.perform(post("/internal/v1/auth/introspect")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("access_key", accessKey))))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/admin/v1/keys/" + keyId + "/disable").header("X-Admin-Token", ADMIN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DISABLED"));
        mockMvc.perform(post("/internal/v1/auth/introspect")
                        .header("X-Internal-Token", INTERNAL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("access_key", accessKey))))
                .andExpect(jsonPath("$.authenticated").value(false))
                .andExpect(jsonPath("$.error_code").value("KEY_DISABLED"));

        mockMvc.perform(post("/admin/v1/keys/" + keyId + "/enable").header("X-Admin-Token", ADMIN))
                .andExpect(jsonPath("$.status").value("ACTIVE"));
        mockMvc.perform(post("/internal/v1/auth/introspect")
                        .header("X-Internal-Token", INTERNAL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("access_key", accessKey))))
                .andExpect(jsonPath("$.authenticated").value(true));

        MvcResult rotated = mockMvc.perform(post("/admin/v1/keys/" + keyId + "/rotate")
                        .header("X-Admin-Token", ADMIN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("name", "rotated-key", "grace_seconds", 60))))
                .andExpect(status().isOk())
                .andReturn();
        String newAccessKey = objectMapper.readTree(rotated.getResponse().getContentAsString())
                .get("access_key").asText();
        mockMvc.perform(post("/internal/v1/auth/introspect")
                        .header("X-Internal-Token", INTERNAL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("access_key", newAccessKey))))
                .andExpect(jsonPath("$.authenticated").value(true));
        mockMvc.perform(post("/internal/v1/auth/introspect")
                        .header("X-Internal-Token", INTERNAL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("access_key", accessKey))))
                .andExpect(jsonPath("$.authenticated").value(true));

        mockMvc.perform(post("/admin/v1/keys/" + keyId + "/revoke").header("X-Admin-Token", ADMIN))
                .andExpect(jsonPath("$.status").value("REVOKED"));
        mockMvc.perform(post("/internal/v1/auth/introspect")
                        .header("X-Internal-Token", INTERNAL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("access_key", accessKey))))
                .andExpect(jsonPath("$.error_code").value("KEY_REVOKED"));
    }

    @Test
    void policyOverrideMergesAndRejectsGlobalOnlyFields() throws Exception {
        String tenantId = "t-policy-" + shortId();
        createTenant(tenantId);

        mockMvc.perform(put("/admin/v1/tenants/" + tenantId + "/policy")
                        .header("X-Admin-Token", ADMIN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("qps_limit", 7, "first_token_timeout_ms", 1500, "hitl_enabled", true))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.effective_policy.qps_limit").value(7))
                .andExpect(jsonPath("$.effective_policy.first_token_timeout_ms").value(1500))
                .andExpect(jsonPath("$.effective_policy.daily_request_limit").value(1000))
                .andExpect(jsonPath("$.effective_policy.hitl_enabled").value(true));

        mockMvc.perform(put("/admin/v1/tenants/" + tenantId + "/policy")
                        .header("X-Admin-Token", ADMIN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("global_qps_limit", 99))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("INVALID_POLICY_FIELD"));

        mockMvc.perform(put("/admin/v1/tenants/" + tenantId + "/policy")
                        .header("X-Admin-Token", ADMIN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("circuit_error_rate_threshold", 2.0))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void routesAndSnapshotReflectPublishedConfig() throws Exception {
        String tenantId = "t-route-" + shortId();
        createTenant(tenantId);
        String agentId = "agent-" + shortId();
        mockMvc.perform(post("/admin/v1/routes/agents")
                        .header("X-Admin-Token", ADMIN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("tenant_id", tenantId, "agent_id", agentId,
                                "upstream_url", "http://localhost:9999/run",
                                "stream_url", "http://localhost:9999/stream",
                                "weight", 100, "enabled", true))))
                .andExpect(status().isCreated());
        mockMvc.perform(post("/admin/v1/routes/models")
                        .header("X-Admin-Token", ADMIN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("model_name", "test-model-" + shortId(),
                                "upstream_url", "http://localhost:9999/llm",
                                "weight", 100, "enabled", true))))
                .andExpect(status().isCreated());
        MvcResult snapshot = mockMvc.perform(get("/admin/v1/config/current").header("X-Admin-Token", ADMIN))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode root = objectMapper.readTree(snapshot.getResponse().getContentAsString());
        assertThat(root.get("version").asLong()).isGreaterThan(0);
        assertThat(root.get("tenants").findValuesAsText("tenant_id")).contains(tenantId);
        assertThat(root.get("agent_routes").findValuesAsText("agent_id")).contains(agentId);

        mockMvc.perform(post("/admin/v1/tenants")
                        .header("X-Admin-Token", ADMIN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("tenant_id", tenantId, "tenant_name", "duplicate",
                                "quota_template_name", "free"))))
                .andExpect(status().isConflict());
    }

    private void createTenant(String tenantId) throws Exception {
        mockMvc.perform(post("/admin/v1/tenants")
                        .header("X-Admin-Token", ADMIN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of(
                                "tenant_id", tenantId,
                                "tenant_name", "Test " + tenantId,
                                "contact_email", "test@example.com",
                                "quota_template_name", "free",
                                "allowed_agents", List.of("support-bot"),
                                "allowed_tools", List.of("search_knowledge"),
                                "allowed_models", List.of("gpt-4o-mini"),
                                "agent_allowed_tools", Map.of("support-bot", List.of("search_knowledge"))))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.tenant_id").value(tenantId));
    }

    private String json(Object value) throws Exception {
        return objectMapper.writeValueAsString(value);
    }

    private static String shortId() {
        return UUID.randomUUID().toString().substring(0, 8);
    }
}
