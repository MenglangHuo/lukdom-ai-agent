package com.bronx.ai.reliability.service;

import com.bronx.ai.common.exception.ConcurrentCoordinationException;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.bronx.ai.reliability.config.LockProperties;
import com.bronx.ai.reliability.dto.TenantLockKey;

class DistributedLockServiceTest {

    @Test
    void tenantLockKeysAreStrictlyPrefixedByCompanyId() {
        UUID runId = UUID.randomUUID();
        assertThat(TenantLockKey.runLock(42L, runId))
                .isEqualTo("ai:42:lock:run:" + runId);
        assertThat(TenantLockKey.resourceLock(42L, "order_customerId", "99"))
                .isEqualTo("ai:42:lock:resource:order_customerid:99");
        assertThat(TenantLockKey.idempotencyLock(42L, "abc"))
                .startsWith("ai:42:lock:idempotency:");

        assertThatThrownBy(() -> TenantLockKey.runLock(0L, runId))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void localFallbackEnforcesMutualExclusionReentrancyAndSafeRelease() throws Exception {
        LockProperties props = new LockProperties(true, 5000, 5000, 5000, true);
        DistributedLockService lockService = new DistributedLockService(props);
        String key = TenantLockKey.resourceLock(1L, "order", "77");

        Optional<DistributedLockService.LockLease> first = lockService.acquire(key, 5000);
        assertThat(first).isPresent();

        // Same-thread reentrancy succeeds and preserves outer lock until final close
        Optional<DistributedLockService.LockLease> reentrant = lockService.acquire(key, 5000);
        assertThat(reentrant).isPresent();
        reentrant.get().close();

        // Competing worker thread must fail to acquire while outer lease is held
        final boolean[] otherThreadAcquired = new boolean[1];
        Thread contender = new Thread(() ->
                otherThreadAcquired[0] = lockService.acquire(key, 5000).isPresent());
        contender.start();
        contender.join();
        assertThat(otherThreadAcquired[0]).isFalse();

        // Closing outer lease frees the lock for another thread
        first.get().close();
        Thread nextWorker = new Thread(() -> {
            Optional<DistributedLockService.LockLease> next = lockService.acquire(key, 5000);
            otherThreadAcquired[0] = next.isPresent();
            next.ifPresent(DistributedLockService.LockLease::close);
        });
        nextWorker.start();
        nextWorker.join();
        assertThat(otherThreadAcquired[0]).isTrue();
    }

    @Test
    @SuppressWarnings("unchecked")
    void redisAcquireUsesSetNxPxAndReleaseUsesTokenFencedLuaScript() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        when(valueOps.setIfAbsent(eq("ai:7:lock:run:test"), any(String.class), eq(Duration.ofMillis(5000))))
                .thenReturn(true)
                .thenReturn(false);
        when(redisTemplate.execute(any(RedisScript.class), eq(List.of("ai:7:lock:run:test")), any(String.class)))
                .thenReturn(1L);

        LockProperties props = new LockProperties(true, 5000, 5000, 5000, false);
        DistributedLockService lockService = new DistributedLockService(props, redisTemplate);

        DistributedLockService.LockLease lease = lockService.acquireOrThrow(
                "ai:7:lock:run:test", 5000, "conflict");
        assertThat(lease.redisBacked()).isTrue();
        lease.close();

        verify(redisTemplate).execute(
                any(RedisScript.class), eq(List.of("ai:7:lock:run:test")), eq(lease.token()));

        // When Redis returns false on SET NX and not already held by thread, fail fast
        assertThatThrownBy(() -> lockService.acquireOrThrow("ai:7:lock:run:test", 5000, "conflict"))
                .isInstanceOf(ConcurrentCoordinationException.class)
                .hasMessageContaining("conflict");
        verify(redisTemplate, never()).delete("ai:7:lock:run:test");
    }
}
