package com.urlshortener.web;

import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.util.HtmlUtils;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

/**
 * Renders the friendly HTML page that people see when they click a dead short link in a browser.
 * API clients keep getting JSON problem details; see {@link GlobalExceptionHandler}.
 */
@Component
public class ErrorPageRenderer {

    private final String template;

    public ErrorPageRenderer() {
        try {
            this.template = new ClassPathResource("pages/link-error.html").getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Could not load the error page template", e);
        }
    }

    public String render(HttpStatus status, String heading, String message) {
        return template
                .replace("{{status}}", Integer.toString(status.value()))
                .replace("{{heading}}", HtmlUtils.htmlEscape(heading))
                .replace("{{message}}", HtmlUtils.htmlEscape(message));
    }
}
