package com.urlshortener.config;

import com.urlshortener.id.IdObfuscator;
import com.urlshortener.id.ShortCodeGenerator;
import com.urlshortener.id.SnowflakeIdGenerator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.time.Clock;
import java.util.List;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
public class AppConfig {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    SnowflakeIdGenerator snowflakeIdGenerator(AppProperties properties) {
        return new SnowflakeIdGenerator(properties.snowflake().machineId(), properties.snowflake().epoch());
    }

    @Bean
    ShortCodeGenerator shortCodeGenerator(SnowflakeIdGenerator ids, ShortCodeProperties properties) {
        return new ShortCodeGenerator(ids, new IdObfuscator(properties.secret()));
    }

    /** Loaded once; Spring Data Redis runs it with EVALSHA and falls back to EVAL on a cache miss. */
    @Bean
    @SuppressWarnings("rawtypes")
    RedisScript<List> tokenBucketScript() {
        return RedisScript.of(new ClassPathResource("scripts/token_bucket.lua"), List.class);
    }
}
