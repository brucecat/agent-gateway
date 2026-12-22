package io.agentgateway.dataplane.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Data
@ConfigurationProperties(prefix = "gateway")
public class DataPlaneProperties {

    private String internalToken = "dev-internal-token";
    private boolean redisEnabled = false;
    private Config config = new Config();
    private Auth auth = new Auth();
    private Security security = new Security();
    private Quota quota = new Quota();
    private Events events = new Events();
    private Demo demo = new Demo();
    private Hitl hitl = new Hitl();
    private Proxy proxy = new Proxy();

    @Data
    public static class Config {
        private String controlPlaneUrl = "http://localhost:8081";
        private long refreshIntervalMs = 2000;
        private String cacheFile = "./data/config-cache.json";
        private String redisKey = "gateway:config:current";
        private long requestTimeoutMs = 2000;
    }

    @Data
    public static class Auth {
        private long cacheTtlSeconds = 300;
        private long localCacheTtlSeconds = 60;
        private long requestTimeoutMs = 2000;
        private int localCacheMaxEntries = 10_000;
    }

    @Data
    public static class Security {
        private boolean requireHttps = false;
        private boolean trustForwardedHeaders = false;
        private long maxRequestBytes = 1_048_576;
    }

    @Data
    public static class Quota {
        private String zone = "Asia/Shanghai";
    }

    @Data
    public static class Events {
        /** kafka or http. Both transports spool to disk when delivery fails. */
        private String mode = "http";
        private String httpBaseUrl = "http://localhost:8082";
        private String usageTopic = "agent-gateway-usage";
        private String auditTopic = "agent-gateway-audit";
        private String spoolDir = "./data/spool";
        private long retryIntervalMs = 5000;
        private long httpTimeoutMs = 2000;
        private int spoolMaxFiles = 5000;
        private String kafkaBootstrapServers = "localhost:9092";
    }

    @Data
    public static class Demo {
        private boolean allowMockHeaders = false;
    }

    @Data
    public static class Hitl {
        private String reviewUrl = "http://localhost:8089/hitl/review";
    }

    @Data
    public static class Proxy {
        private long maxParseBytes = 4_194_304;
        private long connectTimeoutMs = 3000;
    }
}
