package com.helix.experiments.benchmarks;

import com.helix.core.polyglot.PolyglotBridge;
import com.helix.core.polyglot.PolyglotContextPool;
import org.graalvm.polyglot.Context;
import org.openjdk.jmh.annotations.*;

import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * JMH benchmark suite measuring {@link PolyglotContextPool} acquire/release overhead
 * and warm guest-language evaluation throughput for Python and JavaScript snippets
 * via {@link PolyglotBridge}.
 */
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 1, time = 1)
@Measurement(iterations = 2, time = 1)
@State(Scope.Thread)
@Fork(0)
public class PolyglotContextPoolBenchmark {

    private PolyglotContextPool pool;
    private PolyglotBridge bridge;
    private Map<String, Object> bindings;

    @Setup
    public void setup() {
        this.pool = new PolyglotContextPool(4);
        this.pool.preWarm("js", "python");
        this.bridge = new PolyglotBridge(pool);
        this.bindings = Map.of(
                "amount", 1500.0,
                "factor", 0.15
        );
        // Warm guest AST/JIT paths
        for (int i = 0; i < 10; i++) {
            bridge.evaluate("js", "amount * factor", bindings);
            bridge.evaluate("python", "amount * factor", bindings);
        }
    }

    @TearDown
    public void tearDown() {
        if (bridge != null) {
            bridge.close();
            bridge = null;
        }
        if (pool != null) {
            pool.close();
            pool = null;
        }
    }

    /**
     * Measures pure {@link PolyglotContextPool#acquire(String)} and {@link PolyglotContextPool#release(String, Context)}
     * leasing overhead for pre-warmed JavaScript contexts.
     *
     * @return leased context instance
     */
    @Benchmark
    public Context benchmarkAcquireReleaseJs() {
        Context ctx = pool.acquire("js");
        pool.release("js", ctx);
        return ctx;
    }

    /**
     * Measures pure {@link PolyglotContextPool#acquire(String)} and {@link PolyglotContextPool#release(String, Context)}
     * leasing overhead for pre-warmed Python contexts.
     *
     * @return leased context instance
     */
    @Benchmark
    public Context benchmarkAcquireReleasePython() {
        Context ctx = pool.acquire("python");
        pool.release("python", ctx);
        return ctx;
    }

    /**
     * Measures warm JavaScript snippet evaluation throughput via {@link PolyglotBridge}.
     *
     * @return evaluated numeric result
     */
    @Benchmark
    public Object benchmarkWarmJsEvaluation() {
        return bridge.evaluate("js", "amount * factor", bindings);
    }

    /**
     * Measures warm Python snippet evaluation throughput via {@link PolyglotBridge}.
     *
     * @return evaluated numeric result
     */
    @Benchmark
    public Object benchmarkWarmPythonEvaluation() {
        return bridge.evaluate("python", "amount * factor", bindings);
    }
}
