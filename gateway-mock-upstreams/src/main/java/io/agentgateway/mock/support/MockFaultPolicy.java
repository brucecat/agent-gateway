package io.agentgateway.mock.support;

import io.agentgateway.mock.config.MockFaultProperties;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * Resolves the fault-injection headers used by the mock upstreams. Unknown
 * fault names are ignored; the caller simply continues with normal behaviour.
 */
@Component
public class MockFaultPolicy {

    public static final String FAULT_HEADER = "X-Mock-Fault";
    public static final String DELAY_HEADER = "X-Mock-Delay-Ms";
    public static final String TTFT_HEADER = "X-Mock-TTFT-Ms";
    public static final String CHUNK_DELAY_HEADER = "X-Mock-Chunk-Delay-Ms";

    public static final String AGENT_5XX = "agent-5xx";
    public static final String AGENT_TIMEOUT = "agent-timeout";
    public static final String AGENT_SLOW = "agent-slow";
    public static final String STREAM_TTFT_TIMEOUT = "stream-ttft-timeout";
    public static final String STREAM_ERROR = "stream-error";
    public static final String TOOL_5XX = "tool-5xx";
    public static final String TOOL_TIMEOUT = "tool-timeout";
    public static final String LLM_5XX = "llm-5xx";

    private static final long DEFAULT_AGENT_TTFT_MS = 80;
    private static final long DEFAULT_AGENT_CHUNK_DELAY_MS = 15;
    private static final long DEFAULT_LLM_TTFT_MS = 80;

    private final MockFaultProperties properties;

    public MockFaultPolicy(MockFaultProperties properties) {
        this.properties = properties;
    }

    public Set<String> faults(HttpHeaders headers) {
        List<String> headerValues = headers.get(FAULT_HEADER);
        if (headerValues == null || headerValues.isEmpty()) {
            return Set.of();
        }
        Set<String> faults = new HashSet<>();
        for (String headerValue : headerValues) {
            if (headerValue == null) {
                continue;
            }
            for (String token : headerValue.split(",")) {
                String normalized = token.trim().toLowerCase(Locale.ROOT);
                if (!normalized.isEmpty()) {
                    faults.add(normalized);
                }
            }
        }
        return Set.copyOf(faults);
    }

    public boolean agentShouldFail(Set<String> faults) {
        return faults.contains(AGENT_5XX);
    }

    public long agentRunDelayMs(HttpHeaders headers, Set<String> faults) {
        if (faults.contains(AGENT_TIMEOUT)) {
            return properties.getTimeoutDelayMs();
        }
        if (faults.contains(AGENT_SLOW)) {
            return properties.getSlowDelayMs();
        }
        return headerMs(headers, DELAY_HEADER).orElse(0L);
    }

    public long agentStreamTtftMs(HttpHeaders headers) {
        return headerMs(headers, TTFT_HEADER).orElse(DEFAULT_AGENT_TTFT_MS);
    }

    public long agentStreamChunkDelayMs(HttpHeaders headers) {
        return headerMs(headers, CHUNK_DELAY_HEADER).orElse(DEFAULT_AGENT_CHUNK_DELAY_MS);
    }

    public boolean toolShouldFail(Set<String> faults) {
        return faults.contains(TOOL_5XX);
    }

    public long toolDelayMs(HttpHeaders headers, Set<String> faults) {
        if (faults.contains(TOOL_TIMEOUT)) {
            return properties.getTimeoutDelayMs();
        }
        return headerMs(headers, DELAY_HEADER).orElse(0L);
    }

    public boolean llmShouldFail(Set<String> faults, String provider) {
        return faults.contains(LLM_5XX) || faults.contains("llm-" + provider + "-5xx");
    }

    public String llmFailureToken(Set<String> faults, String provider) {
        if (faults.contains(LLM_5XX)) {
            return LLM_5XX;
        }
        return "llm-" + provider + "-5xx";
    }

    public long llmInitialDelayMs(HttpHeaders headers, Set<String> faults, String provider, boolean stream) {
        if (faults.contains("llm-timeout") || faults.contains("llm-" + provider + "-timeout")) {
            return properties.getTimeoutDelayMs();
        }
        if (faults.contains("llm-slow") || faults.contains("llm-" + provider + "-slow")) {
            return properties.getSlowDelayMs();
        }
        Optional<Long> ttft = headerMs(headers, TTFT_HEADER);
        if (ttft.isPresent()) {
            return ttft.get();
        }
        Optional<Long> explicitDelay = headerMs(headers, DELAY_HEADER);
        if (explicitDelay.isPresent()) {
            return explicitDelay.get();
        }
        return stream ? DEFAULT_LLM_TTFT_MS : 0L;
    }

    public long llmChunkDelayMs(HttpHeaders headers) {
        return headerMs(headers, CHUNK_DELAY_HEADER).orElse(0L);
    }

    private Optional<Long> headerMs(HttpHeaders headers, String headerName) {
        String value = headers.getFirst(headerName);
        if (value == null || value.isBlank()) {
            return Optional.empty();
        }
        try {
            long parsed = Long.parseLong(value.trim());
            return parsed >= 0 ? Optional.of(parsed) : Optional.empty();
        } catch (NumberFormatException ignored) {
            return Optional.empty();
        }
    }
}
