package com.urlshortener.ratelimit;

import com.urlshortener.AbstractIntegrationTest;
import com.urlshortener.config.AppProperties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The test profile sets the "create" bucket to capacity 5 with a near-zero refill rate. */
class RateLimitIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private TokenBucketRateLimiter limiter;

    @Test
    void returns429WithRetryAfterOnceTheBucketIsEmpty() throws Exception {
        for (int i = 0; i < 5; i++) {
            mockMvc.perform(createFrom("198.51.100.7"))
                    .andExpect(status().isCreated())
                    .andExpect(header().string("X-RateLimit-Limit", "5"))
                    .andExpect(header().string("X-RateLimit-Remaining", Integer.toString(4 - i)));
        }

        mockMvc.perform(createFrom("198.51.100.7"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(header().string("X-RateLimit-Remaining", "0"))
                .andExpect(jsonPath("$.title").value("Too many requests"));
    }

    @Test
    void eachClientHasItsOwnBucket() throws Exception {
        for (int i = 0; i < 5; i++) {
            mockMvc.perform(createFrom("198.51.100.7")).andExpect(status().isCreated());
        }
        mockMvc.perform(createFrom("198.51.100.7")).andExpect(status().isTooManyRequests());

        mockMvc.perform(createFrom("203.0.113.99")).andExpect(status().isCreated());
    }

    @Test
    void bucketRefillsOverTime() throws Exception {
        AppProperties.Bucket bucket = new AppProperties.Bucket(2, 5); // 1 token every 200 ms

        assertThat(limiter.tryConsume("test:refill", bucket).allowed()).isTrue();
        assertThat(limiter.tryConsume("test:refill", bucket).allowed()).isTrue();
        RateLimitDecision denied = limiter.tryConsume("test:refill", bucket);
        assertThat(denied.allowed()).isFalse();
        assertThat(denied.retryAfter().toMillis()).isBetween(1L, 200L);

        Thread.sleep(300);

        assertThat(limiter.tryConsume("test:refill", bucket).allowed()).isTrue();
    }

    @Test
    void idleBucketsExpireFromRedis() {
        limiter.tryConsume("test:ttl", new AppProperties.Bucket(10, 1)); // full again after 10 s

        assertThat(redis.getExpire("rate:test:ttl")).isBetween(1L, 10L);
        assertThat(redis.opsForHash().keys("rate:test:ttl")).containsExactlyInAnyOrder("tokens", "ts");
    }

    private static MockHttpServletRequestBuilder createFrom(String clientIp) {
        return post("/api/v1/urls")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"longUrl\": \"https://example.com/page\"}")
                .with(request -> {
                    request.setRemoteAddr(clientIp);
                    return request;
                });
    }
}
