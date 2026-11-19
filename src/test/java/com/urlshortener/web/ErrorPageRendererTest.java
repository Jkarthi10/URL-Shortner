package com.urlshortener.web;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import static org.assertj.core.api.Assertions.assertThat;

class ErrorPageRendererTest {

    private final ErrorPageRenderer renderer = new ErrorPageRenderer();

    @Test
    void fillsInStatusHeadingAndMessage() {
        String html = renderer.render(HttpStatus.GONE, "This link has expired", "It no longer redirects.");

        assertThat(html)
                .contains("<p class=\"error-code\">410</p>")
                .contains("<h1>This link has expired</h1>")
                .contains("It no longer redirects.")
                .doesNotContain("{{");
    }

    @Test
    void escapesHtmlInTheMessage() {
        String html = renderer.render(HttpStatus.NOT_FOUND, "<script>alert(1)</script>", "a & b <img src=x>");

        assertThat(html)
                .doesNotContain("<script>alert(1)</script>")
                .contains("&lt;script&gt;alert(1)&lt;/script&gt;")
                .contains("a &amp; b &lt;img src=x&gt;");
    }
}
