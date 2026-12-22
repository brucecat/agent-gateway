package io.agentgateway.dataplane.api;

import io.agentgateway.common.model.AgentRunRequest;
import io.agentgateway.dataplane.proxy.AgentService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

@RestController
@RequestMapping("/v1/agent")
@RequiredArgsConstructor
public class AgentController {

    private final AgentService agentService;

    @PostMapping(value = "/run", consumes = MediaType.APPLICATION_JSON_VALUE)
    public Mono<ResponseEntity<byte[]>> run(@Valid @RequestBody AgentRunRequest request,
                                            ServerWebExchange exchange) {
        return agentService.run(exchange, request);
    }

    @GetMapping("/stream")
    public Mono<Void> stream(@RequestParam("agent_id") String agentId,
                             @RequestParam(value = "input", required = false) String input,
                             @RequestParam(value = "prompt", required = false) String prompt,
                             @RequestParam(value = "model", required = false) String model,
                             @RequestParam(value = "max_tokens", required = false) Integer maxTokens,
                             @RequestParam(value = "session_id", required = false) String sessionId,
                             ServerWebExchange exchange) {
        String effectiveInput = input != null && !input.isBlank() ? input : prompt;
        return agentService.stream(exchange, agentId, effectiveInput, model, maxTokens, sessionId);
    }
}
