package com.urlshortener.web;

import com.urlshortener.common.ApiException;
import com.urlshortener.ratelimit.RateLimitExceededException;
import com.urlshortener.url.AliasUnavailableException;
import com.urlshortener.url.InvalidUrlRequestException;
import com.urlshortener.url.ShortUrlDisabledException;
import com.urlshortener.url.ShortUrlExpiredException;
import com.urlshortener.url.ShortUrlNotFoundException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.csrf.CsrfException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Maps exceptions to responses.
 *
 * <ul>
 *   <li>API clients get RFC 9457 Problem Details ({@code application/problem+json}).</li>
 *   <li>People who click a dead short link in a browser ({@code Accept: text/html}, outside {@code /api})
 *       get a readable HTML page with the same status code.</li>
 * </ul>
 */
@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

    private static final MediaType TEXT_HTML_UTF8 = new MediaType(MediaType.TEXT_HTML, StandardCharsets.UTF_8);

    private final ErrorPageRenderer errorPage;

    public GlobalExceptionHandler(ErrorPageRenderer errorPage) {
        this.errorPage = errorPage;
    }

    @ExceptionHandler(ShortUrlNotFoundException.class)
    ResponseEntity<Object> handleNotFound(ShortUrlNotFoundException e, HttpServletRequest request) {
        ResponseEntity.BodyBuilder response = ResponseEntity.status(HttpStatus.NOT_FOUND);
        return wantsHtml(request)
                ? htmlPage(response, HttpStatus.NOT_FOUND, "Link not found",
                        "This short link doesn't exist. Check it for typos, or create a new one.")
                : response.body(problem(HttpStatus.NOT_FOUND, "Short URL not found", e.getMessage()));
    }

    @ExceptionHandler(ShortUrlExpiredException.class)
    ResponseEntity<Object> handleExpired(ShortUrlExpiredException e, HttpServletRequest request) {
        ResponseEntity.BodyBuilder response = ResponseEntity.status(HttpStatus.GONE);
        return wantsHtml(request)
                ? htmlPage(response, HttpStatus.GONE, "This link has expired",
                        "Whoever created it set an expiry date, so it no longer redirects anywhere.")
                : response.body(problem(HttpStatus.GONE, "Short URL expired", e.getMessage()));
    }

    @ExceptionHandler(ShortUrlDisabledException.class)
    ResponseEntity<Object> handleDisabled(ShortUrlDisabledException e, HttpServletRequest request) {
        ResponseEntity.BodyBuilder response = ResponseEntity.status(HttpStatus.GONE);
        return wantsHtml(request)
                ? htmlPage(response, HttpStatus.GONE, "This link has been disabled",
                        "It was reported or detected as unsafe, so it no longer redirects anywhere.")
                : response.body(problem(HttpStatus.GONE, "Short URL disabled", e.getMessage()));
    }

    /** Errors the client can act on (validation, ownership, conflicts), each carrying its own status. */
    @ExceptionHandler(ApiException.class)
    ResponseEntity<ProblemDetail> handleApiException(ApiException e) {
        return ResponseEntity.status(e.status()).body(problem(e.status(), e.title(), e.getMessage()));
    }

    /** 401: wrong password, bad API key, or not signed in. */
    @ExceptionHandler(AuthenticationException.class)
    ResponseEntity<ProblemDetail> handleUnauthenticated(AuthenticationException e, HttpServletRequest request) {
        String detail;
        if (request.getHeader(HttpHeaders.AUTHORIZATION) != null) {
            detail = e.getMessage();
        } else if (e instanceof BadCredentialsException) {
            detail = "Invalid email or password."; // never say which one was wrong
        } else {
            detail = "Sign in to do this.";
        }
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(problem(HttpStatus.UNAUTHORIZED, "Unauthorized", detail));
    }

    /** 403: signed in but not allowed (e.g. not an admin), or a missing/invalid CSRF token. */
    @ExceptionHandler(AccessDeniedException.class)
    ResponseEntity<ProblemDetail> handleAccessDenied(AccessDeniedException e) {
        String detail = e instanceof CsrfException
                ? "Missing or invalid CSRF token. Reload the page and try again."
                : "You don't have permission to do this.";
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(problem(HttpStatus.FORBIDDEN, "Forbidden", detail));
    }

    @ExceptionHandler(RateLimitExceededException.class)
    ResponseEntity<Object> handleRateLimited(RateLimitExceededException e, HttpServletRequest request) {
        long retryAfter = e.decision().retryAfterSeconds();
        ResponseEntity.BodyBuilder response = ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header(HttpHeaders.RETRY_AFTER, Long.toString(retryAfter));
        return wantsHtml(request)
                ? htmlPage(response, HttpStatus.TOO_MANY_REQUESTS, "Slow down",
                        "Too many requests from your network. Try again in " + retryAfter + " second(s).")
                : response.body(problem(HttpStatus.TOO_MANY_REQUESTS, "Too many requests", e.getMessage()));
    }

    @ExceptionHandler(AliasUnavailableException.class)
    ProblemDetail handleAliasUnavailable(AliasUnavailableException e) {
        return problem(HttpStatus.CONFLICT, "Alias unavailable", e.getMessage());
    }

    @ExceptionHandler(InvalidUrlRequestException.class)
    ProblemDetail handleInvalidRequest(InvalidUrlRequestException e) {
        return problem(HttpStatus.BAD_REQUEST, "Invalid request", e.getMessage());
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

    /** Unknown static paths (e.g. /old-page.html) also get the HTML page when a browser asks. */
    @Override
    protected ResponseEntity<Object> handleNoResourceFoundException(NoResourceFoundException ex, HttpHeaders headers,
                                                                    HttpStatusCode status, WebRequest request) {
        if (request instanceof ServletWebRequest servletRequest && wantsHtml(servletRequest.getRequest())) {
            return htmlPage(ResponseEntity.status(HttpStatus.NOT_FOUND), HttpStatus.NOT_FOUND, "Page not found",
                    "There's nothing at this address.");
        }
        return super.handleNoResourceFoundException(ex, headers, status, request);
    }

    private static boolean wantsHtml(HttpServletRequest request) {
        if (request.getRequestURI().startsWith("/api/")) {
            return false;
        }
        String accept = request.getHeader(HttpHeaders.ACCEPT);
        return accept != null && accept.contains(MediaType.TEXT_HTML_VALUE);
    }

    private ResponseEntity<Object> htmlPage(ResponseEntity.BodyBuilder response, HttpStatus status,
                                            String heading, String message) {
        return response.contentType(TEXT_HTML_UTF8).body(errorPage.render(status, heading, message));
    }

    private static ProblemDetail problem(HttpStatus status, String title, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setTitle(title);
        return problem;
    }
}
