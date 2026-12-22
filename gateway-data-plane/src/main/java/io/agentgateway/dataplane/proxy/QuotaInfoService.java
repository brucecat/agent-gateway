package io.agentgateway.dataplane.proxy;

import io.agentgateway.dataplane.auth.AuthService;
import io.agentgateway.dataplane.quota.QuotaInfo;
import io.agentgateway.dataplane.quota.QuotaService;
import io.agentgateway.dataplane.support.GatewayErrors;
import io.agentgateway.dataplane.support.GatewayException;
import io.agentgateway.dataplane.usage.RequestTracker;
import io.agentgateway.dataplane.usage.UsageService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

@Service
@RequiredArgsConstructor
public class QuotaInfoService {

    private final AuthService authService;
    private final QuotaService quotaService;
    private final UsageService usageService;

    public Mono<ResponseEntity<QuotaInfo>> info(ServerWebExchange exchange) {
        RequestTracker tracker = new RequestTracker(exchange);
        Mono<ResponseEntity<QuotaInfo>> flow = authService.authenticate(exchange)
                .flatMap(auth -> {
                    tracker.setAuth(auth);
                    tracker.setAgentId("quota");
                    tracker.setModel("none");
                    tracker.setRoute("quota");
                    return quotaService.admit(auth, tracker.getRequestId(), 0, false, false, false)
                            .flatMap(admission -> {
                                tracker.setAdmission(admission);
                                return quotaService.info(auth)
                                        .flatMap(info -> usageService.success(tracker, 200, 0, 0, 0, null, false, false)
                                                .thenReturn(ResponseEntity.ok(info)));
                            });
                });
        return flow.onErrorResume(error -> {
            GatewayException gatewayError = GatewayErrors.normalize(error);
            return usageService.failure(tracker, gatewayError.getStatus().value(), gatewayError.getCode(), 0, 0, 0,
                            null, false, false, GatewayErrors.isUpstreamFailure(gatewayError))
                    .then(Mono.error(gatewayError));
        });
    }
}
