package com.urlshortener.analytics;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

@Configuration(proxyBeanMethods = false)
class AnalyticsConfig {

    /** Created at startup if missing. One replica: this deployment has a single Kafka broker. */
    @Bean
    @ConditionalOnProperty(prefix = "app.analytics", name = "enabled", havingValue = "true")
    NewTopic clicksTopic(AnalyticsProperties properties) {
        return TopicBuilder.name(properties.topic())
                .partitions(properties.partitions())
                .replicas(1)
                .build();
    }
}
