package io.agentgateway.mock.api;

import io.agentgateway.mock.api.dto.HitlReviewRequest;
import io.agentgateway.mock.api.dto.HitlReviewResponse;
import io.agentgateway.mock.support.MockIds;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class HitlController {

    @PostMapping("/hitl/review")
    public ResponseEntity<HitlReviewResponse> review(@RequestBody HitlReviewRequest request) {
        HitlReviewResponse response = new HitlReviewResponse(
                "PENDING_REVIEW",
                MockIds.newId("rev_"),
                valueOrDefault(request.toolName(), "unknown"),
                valueOrDefault(request.tenantId(), "unknown"),
                valueOrDefault(request.traceId(), MockIds.newTraceId()));
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(response);
    }

    private String valueOrDefault(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }
}
