package io.agentgateway.dataplane.token;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentgateway.common.model.PolicyConfig;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

class TokenTest {

    @Test
    void estimatesChineseAndAsciiWithoutCallingAnLlm() {
        long chinese = TokenEstimator.estimateText("你好，世界");
        long ascii = TokenEstimator.estimateText("hello world");
        assertThat(chinese).isGreaterThan(ascii);
        assertThat(TokenEstimator.estimateText("")).isZero();
        assertThat(TokenEstimator.estimateText(null)).isZero();

        PolicyConfig policy = new PolicyConfig();
        policy.setTokenReservationMaxOutput(100);
        assertThat(TokenEstimator.estimateReservation(20, 30, policy)).isEqualTo(50);
        assertThat(TokenEstimator.estimateReservation(20, 500, policy)).isEqualTo(120);
    }

    @Test
    void extractsUsageAndEstimatesMissingOutputFromOpenAiResponses() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        UsageExtractor extractor = new UsageExtractor(mapper);
        String json = """
                {"choices":[{"message":{"role":"assistant","content":"hello there"}}],
                 "usage":{"prompt_tokens":9,"completion_tokens":4,"total_tokens":13}}
                """;
        TokenUsage usage = extractor.extract(mapper.readTree(json));
        assertThat(usage.inputTokens()).isEqualTo(9);
        assertThat(usage.outputTokens()).isEqualTo(4);
        assertThat(TokenEstimator.estimateResponseOutput(mapper.readTree(json))).isEqualTo(3);
        assertThat(TokenEstimator.countToolCalls(mapper.readTree(
                "{\"tool_calls\":[{\"tool\":\"a\"},{\"tool\":\"b\"}]}"))).isEqualTo(2);
    }

    @Test
    void sseAccumulatorParsesUsageAcrossChunkBoundariesAndDetectsStreamErrors() {
        ObjectMapper mapper = new ObjectMapper();
        UsageExtractor extractor = new UsageExtractor(mapper);
        SseUsageAccumulator accumulator = new SseUsageAccumulator(mapper, extractor, 1024 * 1024);
        String sse = "event: token\ndata: {\"type\":\"delta\",\"content\":\"hello\"}\n\n"
                + "event: usage\ndata: {\"type\":\"usage\",\"usage\":{\"prompt_tokens\":3,"
                + "\"completion_tokens\":7,\"total_tokens\":10}}\n\ndata: [DONE]\n\n";
        byte[] bytes = sse.getBytes(StandardCharsets.UTF_8);
        accumulator.accept(java.util.Arrays.copyOfRange(bytes, 0, 17));
        accumulator.accept(java.util.Arrays.copyOfRange(bytes, 17, 65));
        accumulator.accept(java.util.Arrays.copyOfRange(bytes, 65, bytes.length));
        SseUsageAccumulator.StreamResult result = accumulator.finish();
        assertThat(result.usage().inputTokens()).isEqualTo(3);
        assertThat(result.usage().outputTokens()).isEqualTo(7);
        assertThat(result.errorCode()).isNull();

        SseUsageAccumulator failed = new SseUsageAccumulator(mapper, extractor, 1024 * 1024);
        failed.accept(("event: error\ndata: {\"type\":\"error\",\"code\":\"STREAM_ERROR\","
                + "\"message\":\"injected\"}\n\n").getBytes(StandardCharsets.UTF_8));
        SseUsageAccumulator.StreamResult errorResult = failed.finish();
        assertThat(errorResult.errorCode()).isEqualTo("STREAM_ERROR");
        assertThat(errorResult.errorMessage()).isEqualTo("injected");
    }

    @Test
    void websocketAccumulatorCountsContentAndUsage() {
        ObjectMapper mapper = new ObjectMapper();
        WebSocketUsageAccumulator accumulator = new WebSocketUsageAccumulator(mapper,
                new UsageExtractor(mapper));
        accumulator.accept("{\"type\":\"delta\",\"content\":\"hi\"}");
        accumulator.accept("{\"type\":\"usage\",\"usage\":{\"prompt_tokens\":2,\"completion_tokens\":5}}");
        WebSocketUsageAccumulator.Result result = accumulator.finish();
        assertThat(result.usage().inputTokens()).isEqualTo(2);
        assertThat(result.usage().outputTokens()).isEqualTo(5);
        assertThat(result.frames()).isEqualTo(2);
    }
}
