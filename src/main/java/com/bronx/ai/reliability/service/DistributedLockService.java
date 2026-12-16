package com.bronx.ai.reliability.service;

import com.bronx.ai.common.exception.ConcurrentCoordinationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import com.bronx.ai.reliability.config.LockProperties;

/**
 * Redis-backed tenant-scoped distributed mutual exclusion with bounded TTLs,
 * same-thread reentrancy for nested run orchestration, and atomic Lua compare-and-delete
 * fencing so expired lock holders cannot release another caller's active lock.
 */
@Service
public class DistributedLockService {

    private static final Logger log = LoggerFactory.getLogger(DistributedLockService.class);

    private static final String RELEASE_LUA_SCRIPT = """
            if redis.call('get', KEYS[1]) == ARGV[1] then
                return redis.call('del', KEYS[1])
            else
                return 0
            end
            """;

    private static final DefaultRedisScript<Long> RELEASE_SCRIPT = buildReleaseScript();
    private static final ThreadLocal<Map<String, ActiveThreadLease>> THREAD_LEASES =
            ThreadLocal.withInitial(HashMap::new);

    private final LockProperties lockProperties;
    private final StringRedisTemplate redisTemplate;
    private final ConcurrentHashMap<String, LocalLockEntry> localLocks = new ConcurrentHashMap<>();

    public DistributedLockService(LockProperties lockProperties) {
        this(lockProperties, (StringRedisTemplate) null);
    }

    public DistributedLockService(
            LockProperties lockProperties,
            StringRedisTemplate redisTemplate
    ) {
        this.lockProperties = Objects.requireNonNull(lockProperties, "lockProperties");
        this.redisTemplate = redisTemplate;
    }

    @Autowired
    public DistributedLockService(
            LockProperties lockProperties,
            ObjectProvider<StringRedisTemplate> redisTemplateProvider
    ) {
        this(
                lockProperties,
                redisTemplateProvider != null ? redisTemplateProvider.getIfAvailable() : null);
    }

    public LockProperties properties() {
        return lockProperties;
    }

    public Optional<LockLease> acquire(String lockKey, long ttlMs) {
        if (!lockProperties.enabled()) {
            return Optional.of(new LockLease(this, lockKey, "disabled-noop", false));
        }
        Objects.requireNonNull(lockKey, "lockKey");
        long effectiveTtlMs = Math.max(500L, ttlMs);

        // Same-thread reentrancy: if this thread already holds an unexpired lease for lockKey,
        // increment its depth instead of deadlocking against ourselves in Redis.
        Map<String, ActiveThreadLease> activeMap = THREAD_LEASES.get();
        ActiveThreadLease existing = activeMap.get(lockKey);
        if (existing != null) {
            if (existing.expiresAt().isAfter(Instant.now())) {
                activeMap.put(lockKey, existing.increment());
                return Optional.of(new LockLease(
                        this, lockKey, existing.token(), existing.redisBacked()));
            }
            activeMap.remove(lockKey);
        }

        // Unique ownerToken ensures release() only deletes our own lock (via Lua compare-and-delete).
        String ownerToken = UUID.randomUUID().toString();
        Instant expiresAt = Instant.now().plusMillis(effectiveTtlMs);

        if (redisTemplate != null) {
            try {
                // Atomic Redis SET NX PX: succeeds only if no other worker currently holds lockKey.
                Boolean acquired = redisTemplate.opsForValue()
                        .setIfAbsent(lockKey, ownerToken, Duration.ofMillis(effectiveTtlMs));
                if (Boolean.TRUE.equals(acquired)) {
                    activeMap.put(lockKey, new ActiveThreadLease(ownerToken, expiresAt, true, 1));
                    log.atDebug()
                            .addKeyValue("lockKey", lockKey)
                            .addKeyValue("ttlMs", effectiveTtlMs)
                            .log("Acquired Redis coordination lock");
                    return Optional.of(new LockLease(this, lockKey, ownerToken, true));
                }
                if (activeMap.isEmpty()) {
                    THREAD_LEASES.remove();
                }
                return Optional.empty();
            } catch (RuntimeException ex) {
                if (!lockProperties.localFallbackEnabled()) {
                    if (activeMap.isEmpty()) {
                        THREAD_LEASES.remove();
                    }
                    throw new ConcurrentCoordinationException(
                            "Coordination lock service unavailable for key: " + lockKey, ex);
                }
                log.atWarn()
                        .addKeyValue("lockKey", lockKey)
                        .addKeyValue("error", ex.getMessage())
                        .log("Redis lock acquire failed; falling back to local JVM lock");
            }
        }

        if (!lockProperties.localFallbackEnabled()) {
            if (activeMap.isEmpty()) {
                THREAD_LEASES.remove();
            }
            throw new ConcurrentCoordinationException(
                    "Distributed Redis lock backend is unavailable for key: " + lockKey);
        }

        Optional<LockLease> local = acquireLocal(lockKey, ownerToken, expiresAt);
        if (local.isPresent()) {
            activeMap.put(lockKey, new ActiveThreadLease(ownerToken, expiresAt, false, 1));
        } else if (activeMap.isEmpty()) {
            THREAD_LEASES.remove();
        }
        return local;
    }

    public LockLease acquireOrThrow(String lockKey, long ttlMs, String conflictMessage) {
        return acquire(lockKey, ttlMs)
                .orElseThrow(() -> new ConcurrentCoordinationException(conflictMessage));
    }

    private Optional<LockLease> acquireLocal(String lockKey, String ownerToken, Instant expiresAt) {
        Instant now = Instant.now();
        LocalLockEntry candidate = new LocalLockEntry(ownerToken, expiresAt);
        LocalLockEntry resulting = localLocks.compute(lockKey, (k, existing) -> {
            if (existing == null || !existing.expiresAt().isAfter(now)) {
                return candidate;
            }
            return existing;
        });
        if (resulting == candidate) {
            return Optional.of(new LockLease(this, lockKey, ownerToken, false));
        }
        return Optional.empty();
    }

    void release(LockLease lease) {
        if (lease == null || "disabled-noop".equals(lease.token())) {
            return;
        }
        Map<String, ActiveThreadLease> activeMap = THREAD_LEASES.get();
        ActiveThreadLease held = activeMap.get(lease.key());
        if (held != null && held.token().equals(lease.token())) {
            if (held.depth() > 1) {
                activeMap.put(lease.key(), held.decrement());
                return;
            }
            activeMap.remove(lease.key());
        }
        if (activeMap.isEmpty()) {
            THREAD_LEASES.remove();
        }

        if (lease.redisBacked() && redisTemplate != null) {
            try {
                Long deleted = redisTemplate.execute(
                        RELEASE_SCRIPT,
                        List.of(lease.key()),
                        lease.token());
                log.atDebug()
                        .addKeyValue("lockKey", lease.key())
                        .addKeyValue("released", deleted != null && deleted > 0)
                        .log("Released Redis coordination lock");
                return;
            } catch (RuntimeException ex) {
                log.atWarn()
                        .addKeyValue("lockKey", lease.key())
                        .addKeyValue("error", ex.getMessage())
                        .log("Failed to release Redis lock via Lua script (will expire by TTL)");
            }
        }
        localLocks.computeIfPresent(lease.key(), (k, existing) ->
                existing.token().equals(lease.token()) ? null : existing);
    }

    private static DefaultRedisScript<Long> buildReleaseScript() {
        DefaultRedisScript<Long> script = new DefaultRedisScript<>();
        script.setScriptText(RELEASE_LUA_SCRIPT);
        script.setResultType(Long.class);
        return script;
    }

    private record LocalLockEntry(String token, Instant expiresAt) {}

    private record ActiveThreadLease(
            String token,
            Instant expiresAt,
            boolean redisBacked,
            int depth
    ) {
        ActiveThreadLease increment() {
            return new ActiveThreadLease(token, expiresAt, redisBacked, depth + 1);
        }

        ActiveThreadLease decrement() {
            return new ActiveThreadLease(token, expiresAt, redisBacked, depth - 1);
        }
    }

    public static final class LockLease implements AutoCloseable {
        private final DistributedLockService lockService;
        private final String key;
        private final String token;
        private final boolean redisBacked;
        private volatile boolean released;

        LockLease(
                DistributedLockService lockService,
                String key,
                String token,
                boolean redisBacked
        ) {
            this.lockService = lockService;
            this.key = key;
            this.token = token;
            this.redisBacked = redisBacked;
        }

        public String key() {
            return key;
        }

        public String token() {
            return token;
        }

        public boolean redisBacked() {
            return redisBacked;
        }

        @Override
        public void close() {
            if (!released) {
                released = true;
                lockService.release(this);
            }
        }
    }
}
