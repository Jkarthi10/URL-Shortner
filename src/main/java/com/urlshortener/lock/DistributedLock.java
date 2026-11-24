package com.urlshortener.lock;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

/**
 * "Only one instance runs this" for scheduled jobs, using a Redis lock (the same idea as ShedLock).
 *
 * <ul>
 *   <li>Acquire: {@code SET lock:<name> <random token> NX PX <ttl>}. Only one instance can create the key.</li>
 *   <li>The TTL guarantees the lock is released even if the holder crashes mid-job.</li>
 *   <li>Release: a Lua compare-and-delete, so an instance whose lock already expired can't delete a lock
 *       that another instance now holds.</li>
 * </ul>
 *
 * If Redis is unreachable the job is skipped: these are maintenance jobs, and skipping a run is safer
 * than running everywhere at once.
 */
@Component
public class DistributedLock {

    private static final Logger log = LoggerFactory.getLogger(DistributedLock.class);
    static final String KEY_PREFIX = "lock:";

    private static final RedisScript<Long> RELEASE = RedisScript.of(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end",
            Long.class);

    private final StringRedisTemplate redis;

    public DistributedLock(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /**
     * Runs {@code task} only if this instance acquires the lock.
     *
     * @param ttl upper bound on how long the task may hold the lock; pick something comfortably longer
     *            than the task normally takes
     * @return true if the task ran here, false if another instance holds the lock (or Redis is down)
     */
    public boolean runExclusively(String name, Duration ttl, Runnable task) {
        String key = KEY_PREFIX + name;
        String token = UUID.randomUUID().toString();

        Boolean acquired;
        try {
            acquired = redis.opsForValue().setIfAbsent(key, token, ttl);
        } catch (DataAccessException e) {
            log.warn("Skipping '{}': could not reach Redis to take the lock ({})", name, e.getMessage());
            return false;
        }
        if (!Boolean.TRUE.equals(acquired)) {
            log.debug("Skipping '{}': another instance holds the lock", name);
            return false;
        }

        try {
            task.run();
            return true;
        } finally {
            try {
                redis.execute(RELEASE, List.of(key), token);
            } catch (DataAccessException e) {
                log.warn("Could not release lock '{}'; it will expire on its own: {}", name, e.getMessage());
            }
        }
    }
}
