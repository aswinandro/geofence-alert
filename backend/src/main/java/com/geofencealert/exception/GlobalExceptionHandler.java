package com.geofencealert.exception;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.lang.Nullable;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Turns every failure into application/problem+json with a catalogue code.
 * Clients never see stack traces, SQL or internal names; unexpected errors are logged
 * in full on the server and answered with a generic 500.
 */
@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(ApiException.class)
    public ResponseEntity<ProblemDetail> handleApi(ApiException e, HttpServletRequest request) {
        ProblemDetail body = Problems.of(e.code(), e.getMessage(), request.getRequestURI());
        e.properties().forEach(body::setProperty);
        return ResponseEntity.status(e.code().status()).body(body);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ProblemDetail> handleUnexpected(Exception e, HttpServletRequest request) {
        log.error("Unhandled error on {} {}", request.getMethod(), request.getRequestURI(), e);
        ProblemDetail body = Problems.of(ErrorCode.INTERNAL_ERROR,
                "An unexpected error occurred. Quote the request id when reporting it.", request.getRequestURI());
        return ResponseEntity.status(ErrorCode.INTERNAL_ERROR.status()).body(body);
    }

    /**
     * Framework exceptions (bad JSON, wrong media type, missing parameter, unknown path...).
     * Spring's default details for these are generic and safe; we only add our code and shape.
     */
    @Override
    protected ResponseEntity<Object> handleExceptionInternal(Exception ex, @Nullable Object body, HttpHeaders headers,
            HttpStatusCode status, WebRequest request) {
        if (status.is5xxServerError()) {
            log.error("Framework error", ex);
        }
        ErrorCode code = ErrorCode.forStatus(status.value());
        String detail = body instanceof ProblemDetail p && p.getDetail() != null && !status.is5xxServerError()
                ? p.getDetail()
                : code.title();
        String path = request instanceof ServletWebRequest swr ? swr.getRequest().getRequestURI() : null;
        return ResponseEntity.status(status).headers(headers).body(Problems.of(status, code, detail, path));
    }
}
