package io.agentgateway.mock.api;

import io.agentgateway.mock.api.dto.MockErrorResponse;
import io.agentgateway.mock.support.MockHttpException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.server.ServerWebInputException;

@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(MockHttpException.class)
    public ResponseEntity<MockErrorResponse> handleMockHttpException(MockHttpException exception) {
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(exception.getStatus())
                .contentType(MediaType.APPLICATION_JSON);
        if (exception.getProvider() != null) {
            builder.header("X-Mock-Provider", exception.getProvider());
        }
        return builder.body(MockErrorResponse.of(
                exception.getCode(), exception.getMessage(), exception.getTraceId()));
    }

    @ExceptionHandler(ServerWebInputException.class)
    public ResponseEntity<MockErrorResponse> handleInvalidRequest(ServerWebInputException exception) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_JSON)
                .body(MockErrorResponse.of(
                        "INVALID_REQUEST", "Invalid request body or parameters", null));
    }
}
