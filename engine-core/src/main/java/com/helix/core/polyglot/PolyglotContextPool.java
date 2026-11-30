package com.helix.core.polyglot;

import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Engine;
import org.graalvm.polyglot.EnvironmentAccess;
import org.graalvm.polyglot.HostAccess;
import org.graalvm.polyglot.PolyglotAccess;
import org.graalvm.polyglot.ResourceLimits;
import org.graalvm.polyglot.io.IOAccess;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Thread-safe pool of pre-warmed, sandboxed Truffle {@link Context} instances keyed by guest language.
 * <p>
 * Pool size defaults to {@value #DEFAULT_POOL_SIZE} and can be overridden via the
 * {@value #POOL_SIZE_PROPERTY} system property. All pooled contexts share a single Truffle
 * {@link Engine} for compiled AST/JIT code reuse while maintaining strict per-context isolation:
 * {@code allowAllAccess(false)}, zero filesystem/network I/O, zero native access, zero host
 * reflection, and {@link ResourceLimits} statement caps.
 */
public class PolyglotContextPool implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(PolyglotContextPool.class);

    public static final String POOL_SIZE_PROPERTY = "helix.polyglot.pool.size";
    public static final int DEFAULT_POOL_SIZE = 4;
    public static final long DEFAULT_STATEMENT_LIMIT = 1_000_000L;
    public static final long DEFAULT_ACQUIRE_TIMEOUT_MS = 5_000L;

    private final int poolSize;
    private final long statementLimit;
    private final long defaultAcquireTimeoutMs;
    private final Engine sharedEngine;
    private final Map<String, LanguagePool> pools = new ConcurrentHashMap<>();
    private final AtomicBoolean closed = new AtomicBoolean(false);

    /**
     * Constructs a pool using {@value #POOL_SIZE_PROPERTY} (default {@value #DEFAULT_POOL_SIZE}).
     */
    public PolyglotContextPool() {
        this(resolveConfiguredPoolSize(), DEFAULT_STATEMENT_LIMIT, DEFAULT_ACQUIRE_TIMEOUT_MS);
    }

    /**
     * Constructs a pool with an explicit per-language capacity.
     *
     * @param poolSize maximum number of contexts per language
     */
    public PolyglotContextPool(int poolSize) {
        this(poolSize, DEFAULT_STATEMENT_LIMIT, DEFAULT_ACQUIRE_TIMEOUT_MS);
    }

    /**
     * Constructs a pool with explicit capacity, statement limit, and acquire timeout.
     *
     * @param poolSize                maximum number of contexts per language
     * @param statementLimit          maximum guest statements per execution ({@code <= 0} disables statement cap)
     * @param defaultAcquireTimeoutMs default wait timeout in milliseconds for {@link #acquire(String)}
     */
    public PolyglotContextPool(int poolSize, long statementLimit, long defaultAcquireTimeoutMs) {
        if (poolSize <= 0) {
            throw new IllegalArgumentException("poolSize must be > 0, got " + poolSize);
        }
        if (defaultAcquireTimeoutMs <= 0) {
            throw new IllegalArgumentException("defaultAcquireTimeoutMs must be > 0, got " + defaultAcquireTimeoutMs);
        }
        this.poolSize = poolSize;
        this.statementLimit = statementLimit;
        this.defaultAcquireTimeoutMs = defaultAcquireTimeoutMs;
        this.sharedEngine = Engine.newBuilder()
                .option("engine.WarnInterpreterOnly", "false")
                .build();
    }

    /**
     * Resolves the configured pool size from {@value #POOL_SIZE_PROPERTY}.
     *
     * @return configured positive pool size
     */
    public static int resolveConfiguredPoolSize() {
        String prop = System.getProperty(POOL_SIZE_PROPERTY);
        if (prop == null || prop.isBlank()) {
            return DEFAULT_POOL_SIZE;
        }
        try {
            int parsed = Integer.parseInt(prop.trim());
            return parsed > 0 ? parsed : DEFAULT_POOL_SIZE;
        } catch (NumberFormatException e) {
            log.warn("Invalid {} value '{}', falling back to {}", POOL_SIZE_PROPERTY, prop, DEFAULT_POOL_SIZE);
            return DEFAULT_POOL_SIZE;
        }
    }

    /**
     * Normalizes a guest language identifier (e.g. {@code javascript} -> {@code js}, {@code py} -> {@code python}).
     *
     * @param language guest language identifier
     * @return canonical Truffle language id
     */
    public static String normalizeLanguage(String language) {
        if (language == null || language.isBlank()) {
            throw new IllegalArgumentException("language cannot be null or blank");
        }
        String normalized = language.trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "python", "py" -> "python";
            case "js", "javascript" -> "js";
            case "ruby", "rb" -> "ruby";
            default -> throw new IllegalArgumentException("Unsupported polyglot guest language: " + language);
        };
    }

    /**
     * Returns {@code true} if the specified guest language runtime is installed in the Truffle {@link Engine}.
     *
     * @param language guest language identifier
     * @return {@code true} when available
     */
    public boolean isLanguageAvailable(String language) {
        String normalized = normalizeLanguage(language);
        return sharedEngine.getLanguages().containsKey(normalized);
    }

    /**
     * Pre-warms {@link #getPoolSize()} sandboxed {@link Context} instances for each requested language.
     *
     * @param languages guest language identifiers to pre-warm
     */
    public void preWarm(String... languages) {
        ensureOpen();
        if (languages == null) {
            return;
        }
        for (String language : languages) {
            String normalized = normalizeLanguage(language);
            LanguagePool pool = poolFor(normalized);
            while (pool.createdCount.get() < poolSize) {
                int slot = pool.createdCount.incrementAndGet();
                if (slot > poolSize) {
                    pool.createdCount.decrementAndGet();
                    break;
                }
                Context ctx = createAndWarmContext(normalized);
                if (!pool.idle.offer(ctx)) {
                    ctx.close(true);
                    pool.createdCount.decrementAndGet();
                    break;
                }
            }
        }
    }

    /**
     * Acquires a sandboxed {@link Context} for the given language, waiting up to the default timeout.
     *
     * @param language guest language identifier
     * @return leased {@link Context} (must be returned via {@link #release(String, Context)})
     */
    public Context acquire(String language) {
        return acquire(language, defaultAcquireTimeoutMs, TimeUnit.MILLISECONDS);
    }

    /**
     * Acquires a sandboxed {@link Context} for the given language within the specified timeout.
     *
     * @param language guest language identifier
     * @param timeout  maximum wait duration
     * @param unit     time unit
     * @return leased {@link Context}
     * @throws PolyglotPoolTimeoutException if no context becomes available before {@code timeout}
     */
    public Context acquire(String language, long timeout, TimeUnit unit) {
        ensureOpen();
        Objects.requireNonNull(unit, "unit cannot be null");
        String normalized = normalizeLanguage(language);
        LanguagePool pool = poolFor(normalized);

        Context ctx = pool.idle.poll();
        if (ctx != null) {
            return ctx;
        }

        // Grow lazily up to poolSize before blocking
        while (true) {
            int current = pool.createdCount.get();
            if (current >= poolSize) {
                break;
            }
            if (pool.createdCount.compareAndSet(current, current + 1)) {
                try {
                    return createAndWarmContext(normalized);
                } catch (RuntimeException e) {
                    pool.createdCount.decrementAndGet();
                    throw e;
                }
            }
        }

        try {
            ctx = pool.idle.poll(timeout, unit);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new PolyglotPoolTimeoutException(
                    "Interrupted while waiting for '" + normalized + "' polyglot context", e);
        }

        if (ctx == null) {
            throw new PolyglotPoolTimeoutException(
                    "Timed out after " + timeout + " " + unit.toString().toLowerCase(Locale.ROOT)
                            + " waiting for available '" + normalized + "' polyglot context (poolSize=" + poolSize + ")");
        }
        return ctx;
    }

    /**
     * Returns a healthy {@link Context} back to the pool.
     *
     * @param language guest language identifier
     * @param context  previously acquired context
     */
    public void release(String language, Context context) {
        releaseOrDiscard(language, context, false);
    }

    /**
     * Returns a {@link Context} to the pool or discards it if {@code poisoned} (e.g. after timeout/cancellation).
     *
     * @param language guest language identifier
     * @param context  previously acquired context
     * @param poisoned {@code true} if the context was closed/cancelled and must be replaced
     */
    public void releaseOrDiscard(String language, Context context, boolean poisoned) {
        if (context == null) {
            return;
        }
        String normalized = normalizeLanguage(language);
        LanguagePool pool = pools.get(normalized);
        if (closed.get() || pool == null || poisoned) {
            closeQuietly(context);
            if (pool != null) {
                pool.createdCount.decrementAndGet();
            }
            return;
        }
        if (!pool.idle.offer(context)) {
            closeQuietly(context);
            pool.createdCount.decrementAndGet();
        }
    }

    /**
     * Returns the configured per-language pool size.
     *
     * @return pool size
     */
    public int getPoolSize() {
        return poolSize;
    }

    /**
     * Returns the number of currently idle contexts for the specified language.
     *
     * @param language guest language identifier
     * @return idle context count
     */
    public int getAvailableCount(String language) {
        LanguagePool pool = pools.get(normalizeLanguage(language));
        return pool == null ? 0 : pool.idle.size();
    }

    /**
     * Returns the total number of live contexts created for the specified language.
     *
     * @param language guest language identifier
     * @return live context count
     */
    public int getCreatedCount(String language) {
        LanguagePool pool = pools.get(normalizeLanguage(language));
        return pool == null ? 0 : pool.createdCount.get();
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        for (LanguagePool pool : pools.values()) {
            Context ctx;
            while ((ctx = pool.idle.poll()) != null) {
                closeQuietly(ctx);
            }
            pool.createdCount.set(0);
        }
        pools.clear();
        try {
            sharedEngine.close(true);
        } catch (RuntimeException e) {
            log.debug("Error closing shared Truffle Engine: {}", e.getMessage());
        }
    }

    private LanguagePool poolFor(String normalizedLanguage) {
        return pools.computeIfAbsent(normalizedLanguage, ignored -> new LanguagePool(poolSize));
    }

    private Context createAndWarmContext(String normalizedLanguage) {
        if (!sharedEngine.getLanguages().containsKey(normalizedLanguage)) {
            throw new IllegalStateException(
                    "Truffle guest language '" + normalizedLanguage + "' is not installed on classpath");
        }
        Context.Builder builder = Context.newBuilder(normalizedLanguage)
                .engine(sharedEngine)
                .allowAllAccess(false)
                .allowIO(IOAccess.NONE)
                .allowNativeAccess(false)
                .allowHostAccess(HostAccess.NONE)
                .allowHostClassLookup(className -> false)
                .allowCreateThread(false)
                .allowCreateProcess(false)
                .allowPolyglotAccess(PolyglotAccess.NONE)
                .allowEnvironmentAccess(EnvironmentAccess.NONE);

        if (statementLimit > 0) {
            builder.resourceLimits(ResourceLimits.newBuilder()
                    .statementLimit(statementLimit, null)
                    .build());
        }

        Context ctx = builder.build();
        ctx.eval(normalizedLanguage, "1");
        return ctx;
    }

    private void ensureOpen() {
        if (closed.get()) {
            throw new IllegalStateException("PolyglotContextPool is closed");
        }
    }

    private static void closeQuietly(Context context) {
        try {
            context.close(true);
        } catch (RuntimeException ignored) {
            // Context may already be closed by timeout watchdog
        }
    }

    private static final class LanguagePool {
        private final BlockingQueue<Context> idle;
        private final AtomicInteger createdCount = new AtomicInteger(0);

        private LanguagePool(int capacity) {
            this.idle = new ArrayBlockingQueue<>(capacity);
        }
    }

    /**
     * Thrown when acquiring a context from {@link PolyglotContextPool} exceeds the configured timeout.
     */
    public static class PolyglotPoolTimeoutException extends IllegalStateException {

        /**
         * Constructs a timeout exception with a detail message.
         *
         * @param message detail message
         */
        public PolyglotPoolTimeoutException(String message) {
            super(message);
        }

        /**
         * Constructs a timeout exception with a detail message and cause.
         *
         * @param message detail message
         * @param cause   underlying cause
         */
        public PolyglotPoolTimeoutException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
