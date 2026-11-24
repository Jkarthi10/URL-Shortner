package com.urlshortener.moderation;

import com.urlshortener.common.ApiException;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ReportServiceTest {

    @ParameterizedTest
    @CsvSource({
            "abc123,                              abc123",
            "/abc123,                             abc123",
            "https://sho.rt/abc123,               abc123",
            "https://sho.rt/abc123/,              abc123",
            "sho.rt/my-alias_2,                   my-alias_2",
            "https://sho.rt/abc123?utm=x#frag,    abc123",
            "'  https://sho.rt/abc123  ',         abc123"
    })
    void extractsTheCodeFromWhateverTheVisitorPasted(String input, String expected) {
        assertThat(ReportService.extractCode(input)).isEqualTo(expected);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "https://sho.rt/", "https://sho.rt/abc.html", "not a link at all"})
    void rejectsInputWithoutACode(String input) {
        assertThatThrownBy(() -> ReportService.extractCode(input)).isInstanceOf(ApiException.class);
    }
}
