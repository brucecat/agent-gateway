package io.agentgateway.controlplane.support;

import io.agentgateway.common.api.ErrorDetail;
import io.agentgateway.common.api.ErrorEnvelope;
import jakarta.validation.ConstraintViolationException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.util.LinkedHashMap;
import java.util.Map;

@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(ControlPlaneException.class)
    public ResponseEntity<ErrorEnvelope> handleControlPlane(ControlPlaneException ex) {
        ErrorDetail detail = new ErrorDetail(ex.getCode(), ex.getMessage(), TraceContext.currentTraceId(),
                ex.getRetryAfterSeconds(), ex.getDetails());
        return ResponseEntity.status(ex.getStatus()).body(new ErrorEnvelope(detail));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ErrorEnvelope> handleValidation(MethodArgumentNotValidException ex) {
        Map<String, Object> details = new LinkedHashMap<>();
        for (FieldError error : ex.getBindingResult().getFieldErrors()) {
            details.put(error.getField(), error.getDefaultMessage());
        }
        ErrorDetail detail = new ErrorDetail("VALIDATION_FAILED", "Request validation failed",
                TraceContext.currentTraceId(), null, details);
        return ResponseEntity.badRequest().body(new ErrorEnvelope(detail));
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ErrorEnvelope> handleConstraint(ConstraintViolationException ex) {
        ErrorDetail detail = new ErrorDetail("VALIDATION_FAILED", ex.getMessage(), TraceContext.currentTraceId(),
                null, Map.of());
        return ResponseEntity.badRequest().body(new ErrorEnvelope(detail));
    }

    @ExceptionHandler({IllegalArgumentException.class, HttpMessageNotReadableException.class,
            MethodArgumentTypeMismatchException.class})
    public ResponseEntity<ErrorEnvelope> handleBadRequest(Exception ex) {
        String message = ex instanceof HttpMessageNotReadableException ? "Malformed JSON request body" : ex.getMessage();
        ErrorDetail detail = new ErrorDetail("BAD_REQUEST", message, TraceContext.currentTraceId(), null, Map.of());
        return ResponseEntity.badRequest().body(new ErrorEnvelope(detail));
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ErrorEnvelope> handleConflict(DataIntegrityViolationException ex) {
        log.warn("Data integrity violation", ex);
        ErrorDetail detail = new ErrorDetail("CONFLICT", "Resource already exists or violates a constraint",
                TraceContext.currentTraceId(), null, Map.of());
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ErrorEnvelope(detail));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorEnvelope> handleUnexpected(Exception ex) {
        log.error("Unhandled control-plane error", ex);
        ErrorDetail detail = new ErrorDetail("INTERNAL_ERROR", "Unexpected control-plane error",
                TraceContext.currentTraceId(), null, Map.of());
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(new ErrorEnvelope(detail));
    }
}
