package io.agentgateway.controlplane.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Data
@ConfigurationProperties(prefix = "gateway")
public class GatewayControlPlaneProperties {

    private String adminToken = "dev-admin-token";
    private String internalToken = "dev-internal-token";
    private boolean redisEnabled = false;
    private int authCacheTtlSeconds = 300;
    private Demo demo = new Demo();
    private Apisix apisix = new Apisix();

    @Data
    public static class Demo {
        private boolean seed = false;
        private String accessKeyT10001 = "ak_live_demo_10001_primary";
        private String accessKeyT10001Support = "ak_live_demo_10001_support";
        private String accessKeyT10002 = "ak_live_demo_10002_primary";
        private String upstreamBaseUrl = "http://localhost:8089";
    }

    @Data
    public static class Apisix {
        private boolean enabled = false;
        private String adminUrl = "http://localhost:9180";
        private String adminKey = "";
        private String upstreamId = "agent-gateway-data-plane";
        private String routeId = "agent-gateway-v1";
        private String dataPlaneNodes = "127.0.0.1:8080";
    }
}
