package com.on.ebx.observability.api;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Map;
import java.util.NoSuchElementException;

/**
 * One answer for every problem of the REST API: {"error": "what to do"} with the status that says whose problem it is.
 * The screens show the error text as it is. A controller may still answer a problem its own way (an EBX that does not
 * answer the data-health picker is a 502).
 * <ul>
 *   <li>IllegalArgumentException: 400, the request (a value, a missing field) must change;</li>
 *   <li>SecurityException: 403;</li>
 *   <li>IllegalStateException: 409, not possible in the current state (try again, or change something first);</li>
 *   <li>NoSuchElementException: 404, what was asked for does not exist (or is switched off);</li>
 *   <li>IOException, UncheckedIOException: 500, a file could not be read or written.</li>
 * </ul>
 */
@RestControllerAdvice(basePackages = "com.on.ebx.observability")
public class ApiErrors {

    private static final Logger LOG = LoggerFactory.getLogger(ApiErrors.class);

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, Object>> badRequest(IllegalArgumentException e) {
        return error(HttpStatus.BAD_REQUEST, e.getMessage());
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MissingServletRequestParameterException.class,
            MethodArgumentTypeMismatchException.class})
    public ResponseEntity<Map<String, Object>> unreadable(Exception e) {
        return error(HttpStatus.BAD_REQUEST, e instanceof HttpMessageNotReadableException
                ? "The request body is not valid JSON for this call." : e.getMessage());
    }

    @ExceptionHandler(SecurityException.class)
    public ResponseEntity<Map<String, Object>> forbidden(SecurityException e) {
        return error(HttpStatus.FORBIDDEN, e.getMessage());
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<Map<String, Object>> conflict(IllegalStateException e) {
        return error(HttpStatus.CONFLICT, e.getMessage());
    }

    @ExceptionHandler(NoSuchElementException.class)
    public ResponseEntity<Map<String, Object>> notFound(NoSuchElementException e) {
        return error(HttpStatus.NOT_FOUND, e.getMessage());
    }

    @ExceptionHandler(UncheckedIOException.class)
    public ResponseEntity<Map<String, Object>> uncheckedIo(UncheckedIOException e) {
        LOG.warn("File problem: {}", e.toString());
        return error(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage());
    }

    @ExceptionHandler(IOException.class)
    public ResponseEntity<Map<String, Object>> io(IOException e) {
        LOG.warn("File problem: {}", e.toString());
        return error(HttpStatus.INTERNAL_SERVER_ERROR, "A file could not be read or written: " + e.getMessage());
    }

    static ResponseEntity<Map<String, Object>> error(HttpStatus status, String message) {
        return ResponseEntity.status(status).body(Map.of("error", message == null || message.isBlank() ? status.getReasonPhrase() : message));
    }
}
