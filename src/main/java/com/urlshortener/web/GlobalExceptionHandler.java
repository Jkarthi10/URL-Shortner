package com.urlshortener.web;

import com.urlshortener.ratelimit.RateLimitExceededException;
import com.urlshortener.url.AliasUnavailableException;
import com.urlshortener.url.InvalidUrlRequestException;
import com.urlshortener.url.ShortUrlExpiredException;
import com.urlshortener.url.ShortUrlNotFoundException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

import java.util.LinkedHashMap;
import java.util.Map;

/** Maps exceptions to RFC 9457 Problem Details ({@code application/problem+json}). */
@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

    @ExceptionHandler(ShortUrlNotFoundException.class)
    ProblemDetail handleNotFound(ShortUrlNotFoundException e) {
        return problem(HttpStatus.NOT_FOUND, "Short URL not found", e.getMessage());
    }

    @ExceptionHandler(ShortUrlExpiredException.class)
    ProblemDetail handleExpired(ShortUrlExpiredException e) {
        return problem(HttpStatus.GONE, "Short URL expired", e.getMessage());
    }

    @ExceptionHandler(AliasUnavailableException.class)
    ProblemDetail handleAliasUnavailable(AliasUnavailableException e) {
        return problem(HttpStatus.CONFLICT, "Alias unavailable", e.getMessage());
    }

    @ExceptionHandler(InvalidUrlRequestException.class)
    ProblemDetail handleInvalidRequest(InvalidUrlRequestException e) {
        return problem(HttpStatus.BAD_REQUEST, "Invalid request", e.getMessage());
    }

    @ExceptionHandler(RateLimitExceededException.class)
    ResponseEntity<ProblemDetail> handleRateLimited(RateLimitExceededException e) {
        ProblemDetail body = problem(HttpStatus.TOO_MANY_REQUESTS, "Too many requests", e.getMessage());
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header(HttpHeaders.RETRY_AFTER, Long.toString(e.decision().retryAfterSeconds()))
                .body(body);
    }

    /** Adds a field -> message map so clients can show validation errors next to inputs. */
    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(MethodArgumentNotValidException ex, HttpHeaders headers,
                                                                  HttpStatusCode status, WebRequest request) {
        Map<String, String> errors = new LinkedHashMap<>();
        ex.getBindingResult().getFieldErrors()
                .forEach(error -> errors.putIfAbsent(error.getField(), error.getDefaultMessage()));
        ProblemDetail body = ex.getBody();
        body.setTitle("Validation failed");
        body.setProperty("errors", errors);
        return handleExceptionInternal(ex, body, headers, status, request);
    }

    private static ProblemDetail problem(HttpStatus status, String title, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setTitle(title);
        return problem;
    }
}
