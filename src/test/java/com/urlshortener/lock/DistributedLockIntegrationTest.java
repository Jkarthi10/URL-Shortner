package com.urlshortener.lock;

import com.urlshortener.AbstractIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;

class DistributedLockIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private DistributedLock lock;

    @Test
    void onlyOneHolderAtATime() {
        AtomicBoolean innerRan = new AtomicBoolean();

        boolean outerRan = lock.runExclusively("job", Duration.ofSeconds(30), () ->
                innerRan.set(lock.runExclusively("job", Duration.ofSeconds(30), () -> { })));

        assertThat(outerRan).isTrue();
        assertThat(innerRan).isFalse(); // a second "instance" was refused while the first held the lock
        assertThat(redis.hasKey("lock:job")).isFalse(); // released afterwards
        assertThat(lock.runExclusively("job", Duration.ofSeconds(30), () -> { })).isTrue();
    }

    @Test
    void releasedEvenWhenTheTaskFails() {
        try {
            lock.runExclusively("failing", Duration.ofSeconds(30), () -> {
                throw new IllegalStateException("boom");
            });
        } catch (IllegalStateException expected) {
            // fine
        }

        assertThat(redis.hasKey("lock:failing")).isFalse();
    }

    @Test
    void neverDeletesALockSomeoneElseNowHolds() {
        lock.runExclusively("slow", Duration.ofSeconds(30), () ->
                // Simulate: our lock expired mid-task and another instance took it over.
                redis.opsForValue().set("lock:slow", "other-instance-token"));

        assertThat(redis.opsForValue().get("lock:slow")).isEqualTo("other-instance-token");
    }

    @Test
    void lockExpiresIfTheHolderDies() {
        redis.opsForValue().set("lock:crashed", "dead-instance", Duration.ofMillis(200));
        assertThat(lock.runExclusively("crashed", Duration.ofSeconds(30), () -> { })).isFalse();

        await(Duration.ofMillis(400));

        assertThat(lock.runExclusively("crashed", Duration.ofSeconds(30), () -> { })).isTrue();
    }

    private static void await(Duration duration) {
        try {
            Thread.sleep(duration.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
