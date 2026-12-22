package io.agentgateway.consumer.api;

import io.agentgateway.consumer.ingest.EventValidationException;
import io.agentgateway.consumer.metrics.ConsumerMetrics;
import io.agentgateway.consumer.storage.AnalyticsStoreException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * Maps failures to the service error envelope. Storage failures become 503 so
 * callers/Kafka can retry; validation failures become 400.
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    private final ConsumerMetrics metrics;

    public GlobalExceptionHandler(ConsumerMetrics metrics) {
        this.metrics = metrics;
    }

    @ExceptionHandler(EventValidationException.class)
    public ResponseEntity<ApiError> handleInvalidEvent(EventValidationException failure) {
        return ResponseEntity.badRequest().body(ApiError.of("INVALID_EVENT", failure.getMessage()));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiError> handleUnreadableBody(HttpMessageNotReadableException failure) {
        metrics.recordIngestFailure();
        return ResponseEntity.badRequest()
                .body(ApiError.of("MALFORMED_JSON", "Request body is missing or is not valid JSON"));
    }

    @ExceptionHandler({MethodArgumentTypeMismatchException.class, MissingServletRequestParameterException.class})
    public ResponseEntity<ApiError> handleBadParameter(Exception failure) {
        return ResponseEntity.badRequest().body(ApiError.of("BAD_REQUEST", failure.getMessage()));
    }

    @ExceptionHandler(AnalyticsStoreException.class)
    public ResponseEntity<ApiError> handleStorageFailure(AnalyticsStoreException failure) {
        log.error("Analytics storage failure: {}", failure.getMessage(), failure);
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(ApiError.of("STORAGE_UNAVAILABLE", "Analytics storage is unavailable; retry the request later"));
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ApiError> handleMethodNotAllowed(HttpRequestMethodNotSupportedException failure) {
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED)
                .body(ApiError.of("METHOD_NOT_ALLOWED", failure.getMessage()));
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ApiError> handleNotFound(NoResourceFoundException failure) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ApiError.of("NOT_FOUND", "Resource not found"));
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ApiError> handleUnsupportedMediaType(HttpMediaTypeNotSupportedException failure) {
        return ResponseEntity.status(HttpStatus.UNSUPPORTED_MEDIA_TYPE)
                .body(ApiError.of("UNSUPPORTED_MEDIA_TYPE", "Content-Type must be application/json"));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiError> handleUnexpected(Exception failure) {
        log.error("Unhandled metrics-consumer error", failure);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(ApiError.of("INTERNAL_ERROR", "Unexpected error while processing the request"));
    }
}
