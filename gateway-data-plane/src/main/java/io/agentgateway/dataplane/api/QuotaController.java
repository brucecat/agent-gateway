package io.agentgateway.dataplane.api;

import io.agentgateway.dataplane.proxy.QuotaInfoService;
import io.agentgateway.dataplane.quota.QuotaInfo;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

@RestController
@RequestMapping("/v1/quota")
@RequiredArgsConstructor
public class QuotaController {

    private final QuotaInfoService quotaInfoService;

    @GetMapping("/info")
    public Mono<ResponseEntity<QuotaInfo>> info(ServerWebExchange exchange) {
        return quotaInfoService.info(exchange);
    }
}
