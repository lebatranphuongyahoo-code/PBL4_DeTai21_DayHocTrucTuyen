package com.pbl4.web;

import java.sql.SQLException;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/** Single place that turns domain failures and bad JSON into the {ok:false,message} API shape. */
@RestControllerAdvice
public class ApiErrors {
    private static final Logger log = LoggerFactory.getLogger(ApiErrors.class);

    /** Database trouble (busy/locked/IO): log the cause, tell the client to retry, never leak details. */
    @ExceptionHandler(SQLException.class)
    public ResponseEntity<?> database(SQLException e) {
        log.error("Database error", e);
        return ResponseEntity.status(503).body(Map.of("ok", false, "message", "Hệ thống đang bận, hãy thử lại."));
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<?> typeMismatch() {
        return ResponseEntity.badRequest().body(Map.of("ok", false, "message", "Dữ liệu gửi lên không hợp lệ."));
    }

    @ExceptionHandler(AuthService.Failure.class)
    public ResponseEntity<?> failure(AuthService.Failure e) {
        return ResponseEntity.status(e.status)
            .body(Map.of("ok", false, "message", e.getMessage(), "errors", e.errors));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<?> malformed() {
        return ResponseEntity.badRequest().body(Map.of("ok", false, "message", "Dữ liệu gửi lên không hợp lệ."));
    }
}
