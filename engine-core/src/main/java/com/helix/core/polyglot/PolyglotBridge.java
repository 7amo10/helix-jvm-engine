package com.helix.core.polyglot;

import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.PolyglotException;
import org.graalvm.polyglot.Value;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Sandboxed bridge for evaluating Truffle guest language scripts (Python, JavaScript, Ruby)
 * inside pooled, capability-restricted {@link Context} instances.
 * <p>
 * Security guarantees:
 * <ul>
 *   <li>All contexts run with {@code allowAllAccess(false)}, zero filesystem/network I/O,
 *       zero native calls, zero host reflection, and zero thread/process creation.</li>
 *   <li>Static policy checks and runtime exception translation convert sandbox breaches
 *       (e.g. {@code import os}, {@code subprocess}, {@code open()}, {@code require('fs')})
 *       into {@link PolyglotSandboxViolationException}.</li>
 *   <li>Execution is bounded by both Truffle {@code ResourceLimits} statement caps and
 *       wall-clock CPU timeouts.</li>
 *   <li>Bindings share primitives and numeric arrays with zero serialization overhead.</li>
 * </ul>
 */
public class PolyglotBridge implements AutoCloseable {

    public static final Duration DEFAULT_EXECUTION_TIMEOUT = Duration.ofSeconds(5);

    private static final List<Pattern> PYTHON_FORBIDDEN_PATTERNS = List.of(
            Pattern.compile("\\bimport\\s+(?:os|subprocess|socket|ctypes|shutil|pathlib|sys|multiprocessing|threading|pty|fcntl|signal|resource|importlib)\\b"),
            Pattern.compile("\\bfrom\\s+(?:os|subprocess|socket|ctypes|shutil|pathlib|sys|multiprocessing|threading|pty|fcntl|signal|resource|importlib)\\b"),
            Pattern.compile("\\b__import__\\s*\\("),
            Pattern.compile("\\bopen\\s*\\("),
            Pattern.compile("\\beval\\s*\\("),
            Pattern.compile("\\bexec\\s*\\(")
    );

    private static final List<Pattern> JS_FORBIDDEN_PATTERNS = List.of(
            Pattern.compile("\\brequire\\s*\\("),
            Pattern.compile("\\bprocess\\s*\\."),
            Pattern.compile("\\bchild_process\\b"),
            Pattern.compile("\\bJava\\s*\\.\\s*(?:type|extend|from)\\b"),
            Pattern.compile("\\bPackages\\s*\\.")
    );

    private static final List<Pattern> RUBY_FORBIDDEN_PATTERNS = List.of(
            Pattern.compile("\\b(?:File|IO|Dir|Socket|TCPSocket|UDPSocket|Process|Kernel)\\s*\\."),
            Pattern.compile("\\b(?:system|exec|spawn|fork|open)\\s*\\(")
    );

    private final PolyglotContextPool contextPool;
    private final boolean ownsPool;
    private final Duration defaultTimeout;
    private final ScheduledExecutorService timeoutWatchdog;

    /**
     * Constructs a {@link PolyglotBridge} backed by a newly created {@link PolyglotContextPool}.
     */
    public PolyglotBridge() {
        this(new PolyglotContextPool(), true, DEFAULT_EXECUTION_TIMEOUT);
    }

    /**
     * Constructs a {@link PolyglotBridge} sharing an externally managed {@link PolyglotContextPool}.
     *
     * @param contextPool shared context pool (not closed when this bridge is closed)
     */
    public PolyglotBridge(PolyglotContextPool contextPool) {
        this(contextPool, false, DEFAULT_EXECUTION_TIMEOUT);
    }

    /**
     * Constructs a {@link PolyglotBridge} with an externally managed pool and custom execution timeout.
     *
     * @param contextPool    shared context pool
     * @param defaultTimeout default CPU execution timeout
     */
    public PolyglotBridge(PolyglotContextPool contextPool, Duration defaultTimeout) {
        this(contextPool, false, defaultTimeout);
    }

    private PolyglotBridge(PolyglotContextPool contextPool, boolean ownsPool, Duration defaultTimeout) {
        this.contextPool = Objects.requireNonNull(contextPool, "contextPool cannot be null");
        this.ownsPool = ownsPool;
        this.defaultTimeout = Objects.requireNonNull(defaultTimeout, "defaultTimeout cannot be null");
        if (defaultTimeout.isNegative() || defaultTimeout.isZero()) {
            throw new IllegalArgumentException("defaultTimeout must be > 0");
        }
        this.timeoutWatchdog = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "helix-polyglot-watchdog");
            t.setDaemon(true);
            return t;
        });
    }

    /**
     * Evaluates a guest script with no host bindings.
     *
     * @param language guest language identifier (e.g. {@code python}, {@code js}, {@code ruby})
     * @param script   guest source code
     * @return evaluated result converted to a Java value
     */
    public Object evaluate(String language, String script) {
        return evaluate(language, script, Map.of(), defaultTimeout);
    }

    /**
     * Evaluates a guest script with zero-copy host bindings.
     *
     * @param language guest language identifier
     * @param script   guest source code
     * @param bindings host variables exposed to guest bindings
     * @return evaluated result converted to a Java value
     */
    public Object evaluate(String language, String script, Map<String, Object> bindings) {
        return evaluate(language, script, bindings, defaultTimeout);
    }

    /**
     * Evaluates a guest script with zero-copy host bindings and an explicit execution timeout.
     *
     * @param language guest language identifier
     * @param script   guest source code
     * @param bindings host variables exposed to guest bindings
     * @param timeout  maximum wall-clock execution duration
     * @return evaluated result converted to a Java value
     */
    public Object evaluate(String language, String script, Map<String, Object> bindings, Duration timeout) {
        String normalized = PolyglotContextPool.normalizeLanguage(language);
        if (script == null || script.isBlank()) {
            throw new IllegalArgumentException("script cannot be null or blank");
        }
        Objects.requireNonNull(timeout, "timeout cannot be null");
        if (timeout.isNegative() || timeout.isZero()) {
            throw new IllegalArgumentException("timeout must be > 0");
        }

        enforceStaticSandboxPolicy(normalized, script);

        Map<String, Object> safeBindings = bindings == null ? Map.of() : bindings;
        Context context = contextPool.acquire(normalized);
        boolean poisoned = false;
        ScheduledFuture<?> watchdogFuture = null;

        try {
            Value guestBindings = context.getBindings(normalized);
            for (Map.Entry<String, Object> entry : safeBindings.entrySet()) {
                guestBindings.putMember(
                        entry.getKey(),
                        PolyglotBindings.toPolyglotValue(normalized, entry.getValue()));
            }

            watchdogFuture = timeoutWatchdog.schedule(
                    () -> context.close(true),
                    timeout.toMillis(),
                    TimeUnit.MILLISECONDS);

            Value result = context.eval(normalized, script);
            return PolyglotBindings.toJavaValue(result);
        } catch (PolyglotException e) {
            if (e.isCancelled() || e.isResourceExhausted()) {
                poisoned = true;
                throw new PolyglotSandboxViolationException(
                        normalized,
                        "RESOURCE_LIMIT",
                        "Polyglot execution exceeded CPU/statement limit in " + normalized + ": " + e.getMessage(),
                        e);
            }
            if (isSecurityViolation(e)) {
                throw new PolyglotSandboxViolationException(
                        normalized,
                        "SANDBOX_VIOLATION",
                        "Sandbox security violation in " + normalized + ": " + e.getMessage(),
                        e);
            }
            throw new IllegalArgumentException(
                    "Polyglot evaluation failed in " + normalized + ": " + e.getMessage(), e);
        } finally {
            if (watchdogFuture != null) {
                watchdogFuture.cancel(false);
            }
            if (!poisoned && !safeBindings.isEmpty()) {
                try {
                    Value guestBindings = context.getBindings(normalized);
                    for (String key : safeBindings.keySet()) {
                        guestBindings.removeMember(key);
                    }
                } catch (RuntimeException ignored) {
                    poisoned = true;
                }
            }
            contextPool.releaseOrDiscard(normalized, context, poisoned);
        }
    }

    /**
     * Returns the underlying {@link PolyglotContextPool}.
     *
     * @return context pool
     */
    public PolyglotContextPool getContextPool() {
        return contextPool;
    }

    @Override
    public void close() {
        timeoutWatchdog.shutdownNow();
        if (ownsPool) {
            contextPool.close();
        }
    }

    private static void enforceStaticSandboxPolicy(String normalizedLanguage, String script) {
        List<Pattern> patterns = switch (normalizedLanguage) {
            case "python" -> PYTHON_FORBIDDEN_PATTERNS;
            case "js" -> JS_FORBIDDEN_PATTERNS;
            case "ruby" -> RUBY_FORBIDDEN_PATTERNS;
            default -> List.of();
        };
        for (Pattern pattern : patterns) {
            Matcher matcher = pattern.matcher(script);
            if (matcher.find()) {
                throw new PolyglotSandboxViolationException(
                        normalizedLanguage,
                        "FORBIDDEN_CAPABILITY",
                        "Prohibited operation '" + matcher.group().trim() + "' rejected by "
                                + normalizedLanguage + " sandbox policy");
            }
        }
    }

    private static boolean isSecurityViolation(PolyglotException e) {
        if (e.isHostException() || e.isExit()) {
            return true;
        }
        String msg = e.getMessage();
        if (msg == null) {
            return false;
        }
        String lower = msg.toLowerCase(Locale.ROOT);
        return lower.contains("permissionerror")
                || lower.contains("oserror")
                || lower.contains("securityexception")
                || lower.contains("accessdenied")
                || lower.contains("not allowed")
                || lower.contains("operation is not permitted")
                || lower.contains("polyglot access")
                || lower.contains("host access")
                || lower.contains("i/o access");
    }
}
