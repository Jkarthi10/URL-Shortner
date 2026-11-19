package com.urlshortener;

import com.jayway.jsonpath.JsonPath;
import com.urlshortener.url.ShortUrlRepository;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Boots the full application against real PostgreSQL and Redis containers. All subclasses share one
 * Spring context (and therefore one pair of containers); state is wiped before each test.
 */
@SpringBootTest(properties = {
        "app.rate-limit.buckets.create.capacity=5",
        "app.rate-limit.buckets.create.refill-per-second=0.01",
        "app.cleanup.enabled=false"
})
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@Testcontainers(disabledWithoutDocker = true)
public abstract class AbstractIntegrationTest {

    @Autowired
    protected MockMvc mockMvc;

    @Autowired
    protected StringRedisTemplate redis;

    @Autowired
    protected ShortUrlRepository repository;

    @BeforeEach
    void resetState() {
        repository.deleteAll();
        redis.execute((RedisCallback<Void>) connection -> {
            connection.serverCommands().flushAll();
            return null;
        });
    }

    /** POSTs the JSON body, asserts 201 Created and returns the new short code. */
    protected String createShortUrl(String json) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/urls")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json))
                .andExpect(status().isCreated())
                .andReturn();
        return JsonPath.read(result.getResponse().getContentAsString(), "$.shortCode");
    }
}
