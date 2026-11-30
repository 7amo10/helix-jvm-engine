package com.helix.core.polyglot;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class PolyglotBridgeTest {

    private static PolyglotContextPool pool;
    private static PolyglotBridge bridge;

    @BeforeAll
    static void setUpClass() {
        pool = new PolyglotContextPool(4);
        pool.preWarm("js", "python");
        bridge = new PolyglotBridge(pool);
    }

    @AfterAll
    static void tearDownClass() {
        if (bridge != null) {
            bridge.close();
        }
        if (pool != null) {
            pool.close();
        }
    }

    @Test
    @DisplayName("Evaluates JavaScript with primitive and zero-copy numeric array bindings")
    void testJavaScriptEvaluationWithBindings() {
        double[] scores = {0.2, 0.85, 0.95};
        Object result = bridge.evaluate(
                "js",
                "amount > 1000 && scores[1] > 0.8 && ctx.active === true",
                Map.of(
                        "amount", 1500.0,
                        "scores", scores,
                        "ctx", Map.of("active", true)
                )
        );
        assertEquals(Boolean.TRUE, result);
    }

    @Test
    @DisplayName("Evaluates Python with primitive and zero-copy numeric array bindings")
    void testPythonEvaluationWithBindings() {
        double[] weights = {1.5, 2.5, 3.0};
        Object result = bridge.evaluate(
                "python",
                "sum(weights[i] for i in range(len(weights))) * factor",
                Map.of(
                        "weights", weights,
                        "factor", 2.0
                )
        );
        assertInstanceOf(Number.class, result);
        assertEquals(14.0, ((Number) result).doubleValue(), 1e-9);
    }

    @Test
    @DisplayName("Rejects Python import os and subprocess with PolyglotSandboxViolationException")
    void testPythonSandboxViolations() {
        PolyglotSandboxViolationException osEx = assertThrows(
                PolyglotSandboxViolationException.class,
                () -> bridge.evaluate("python", "import os\nos.listdir('/')")
        );
        assertEquals("python", osEx.getLanguage());

        assertThrows(
                PolyglotSandboxViolationException.class,
                () -> bridge.evaluate("python", "import subprocess\nsubprocess.run(['ls'])")
        );

        assertThrows(
                PolyglotSandboxViolationException.class,
                () -> bridge.evaluate("python", "open('/etc/passwd', 'r').read()")
        );
    }

    @Test
    @DisplayName("Rejects JavaScript require, process, and Java host lookup with PolyglotSandboxViolationException")
    void testJavaScriptSandboxViolations() {
        assertThrows(
                PolyglotSandboxViolationException.class,
                () -> bridge.evaluate("js", "const fs = require('fs'); fs.readFileSync('/etc/passwd')")
        );

        assertThrows(
                PolyglotSandboxViolationException.class,
                () -> bridge.evaluate("js", "process.exit(1)")
        );

        assertThrows(
                PolyglotSandboxViolationException.class,
                () -> bridge.evaluate("js", "Java.type('java.lang.Runtime').getRuntime()")
        );
    }

    @Test
    @DisplayName("Rejects arbitrary host objects in bindings to prevent host reflection leaks")
    void testRejectsArbitraryHostObjectBinding() {
        assertThrows(
                PolyglotSandboxViolationException.class,
                () -> bridge.evaluate("js", "1 + 1", Map.of("hostObj", new Object()))
        );
    }

    @Test
    @DisplayName("Enforces execution timeout and replenishes pool after cancellation")
    void testExecutionTimeoutAndPoolRecovery() {
        assertThrows(
                PolyglotSandboxViolationException.class,
                () -> bridge.evaluate("js", "while (true) {}", Map.of(), Duration.ofMillis(100))
        );

        // Pool must remain healthy for subsequent evaluations
        Object healthy = bridge.evaluate("js", "21 * 2");
        assertEquals(42, ((Number) healthy).intValue());
    }

    @Test
    @DisplayName("Pre-warmed context pool delivers sub-2ms average execution latency")
    void testPreWarmedSub2MsLatency() {
        Map<String, Object> bindings = Map.of("x", 10.5, "y", 2.0);
        // JIT/AST warm-up iterations
        for (int i = 0; i < 20; i++) {
            bridge.evaluate("js", "x * y + 1", bindings);
            bridge.evaluate("python", "x * y + 1", bindings);
        }

        int iterations = 100;
        long jsStart = System.nanoTime();
        for (int i = 0; i < iterations; i++) {
            Object res = bridge.evaluate("js", "x * y + 1", bindings);
            assertEquals(22.0, ((Number) res).doubleValue(), 1e-9);
        }
        double jsAvgMs = (System.nanoTime() - jsStart) / 1_000_000.0 / iterations;
        assertTrue(jsAvgMs < 2.0,
                String.format("Pre-warmed JS average latency should be < 2 ms, was %.3f ms", jsAvgMs));

        long pyStart = System.nanoTime();
        for (int i = 0; i < iterations; i++) {
            Object res = bridge.evaluate("python", "x * y + 1", bindings);
            assertEquals(22.0, ((Number) res).doubleValue(), 1e-9);
        }
        double pyAvgMs = (System.nanoTime() - pyStart) / 1_000_000.0 / iterations;
        assertTrue(pyAvgMs < 2.0,
                String.format("Pre-warmed Python average latency should be < 2 ms, was %.3f ms", pyAvgMs));
    }
}
