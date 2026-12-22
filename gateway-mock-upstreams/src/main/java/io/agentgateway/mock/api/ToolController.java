package io.agentgateway.mock.api;

import io.agentgateway.mock.api.dto.ToolCallRequest;
import io.agentgateway.mock.api.dto.ToolCallResponse;
import io.agentgateway.mock.service.ToolService;
import io.agentgateway.mock.support.MockFaultPolicy;
import io.agentgateway.mock.support.MockHttpException;
import io.agentgateway.mock.support.MockIds;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.Map;
import java.util.Set;

@RestController
public class ToolController {

    private final ToolService toolService;
    private final MockFaultPolicy faultPolicy;

    public ToolController(ToolService toolService, MockFaultPolicy faultPolicy) {
        this.toolService = toolService;
        this.faultPolicy = faultPolicy;
    }

    @PostMapping("/tools/{toolName}/call")
    public Mono<ResponseEntity<ToolCallResponse>> call(
            @PathVariable String toolName,
            @RequestBody ToolCallRequest request,
            @RequestHeader HttpHeaders headers) {

        Set<String> faults = faultPolicy.faults(headers);
        if (faultPolicy.toolShouldFail(faults)) {
            return Mono.error(new MockHttpException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "MOCK_INJECTED_FAULT",
                    "Injected fault: " + MockFaultPolicy.TOOL_5XX,
                    "tool",
                    request.traceId()));
        }
        if (!toolService.supports(toolName)) {
            return Mono.error(new MockHttpException(
                    HttpStatus.NOT_FOUND,
                    "TOOL_NOT_FOUND",
                    "Unknown mock tool: " + toolName,
                    "tool",
                    request.traceId()));
        }

        long delayMs = faultPolicy.toolDelayMs(headers, faults);
        Mono<ToolCallResponse> response = Mono.fromSupplier(() -> {
            Map<String, Object> result = toolService.execute(toolName, request.arguments())
                    .orElseThrow(() -> new IllegalStateException("Supported tool returned no result: " + toolName));
            return new ToolCallResponse(
                    toolName,
                    valueOrDefault(request.tenantId(), "unknown"),
                    valueOrDefault(request.agentId(), "unknown"),
                    result,
                    valueOrDefault(request.traceId(), MockIds.newTraceId()));
        });
        if (delayMs > 0) {
            response = response.delayElement(Duration.ofMillis(delayMs));
        }
        return response.map(body -> ResponseEntity.ok()
                .header("X-Mock-Provider", "tool")
                .body(body));
    }

    private String valueOrDefault(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }
}
