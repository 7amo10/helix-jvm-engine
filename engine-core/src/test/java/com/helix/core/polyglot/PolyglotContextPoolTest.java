package com.helix.core.polyglot;

import org.graalvm.polyglot.Context;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class PolyglotContextPoolTest {

    @Test
    @DisplayName("Configures pool size from helix.polyglot.pool.size system property")
    void testPoolSizeSystemPropertyConfiguration() {
        String previous = System.getProperty(PolyglotContextPool.POOL_SIZE_PROPERTY);
        try {
            System.setProperty(PolyglotContextPool.POOL_SIZE_PROPERTY, "6");
            assertEquals(6, PolyglotContextPool.resolveConfiguredPoolSize());

            try (PolyglotContextPool pool = new PolyglotContextPool()) {
                assertEquals(6, pool.getPoolSize());
            }
        } finally {
            if (previous == null) {
                System.clearProperty(PolyglotContextPool.POOL_SIZE_PROPERTY);
            } else {
                System.setProperty(PolyglotContextPool.POOL_SIZE_PROPERTY, previous);
            }
        }
    }

    @Test
    @DisplayName("Pre-warms contexts and enforces acquire timeout when pool is exhausted")
    void testPreWarmAcquireReleaseAndTimeout() {
        try (PolyglotContextPool pool = new PolyglotContextPool(2)) {
            pool.preWarm("js");
            assertEquals(2, pool.getCreatedCount("js"));
            assertEquals(2, pool.getAvailableCount("js"));

            Context c1 = pool.acquire("js", 100, TimeUnit.MILLISECONDS);
            Context c2 = pool.acquire("js", 100, TimeUnit.MILLISECONDS);
            assertEquals(0, pool.getAvailableCount("js"));

            assertThrows(
                    PolyglotContextPool.PolyglotPoolTimeoutException.class,
                    () -> pool.acquire("js", 50, TimeUnit.MILLISECONDS)
            );

            pool.release("js", c1);
            pool.release("js", c2);
            assertEquals(2, pool.getAvailableCount("js"));
        }
    }

    @Test
    @DisplayName("Discards poisoned contexts and decrements live count cleanly")
    void testDiscardPoisonedContext() {
        try (PolyglotContextPool pool = new PolyglotContextPool(2)) {
            Context c1 = pool.acquire("js");
            assertEquals(1, pool.getCreatedCount("js"));

            pool.releaseOrDiscard("js", c1, true);
            assertEquals(0, pool.getCreatedCount("js"));
            assertEquals(0, pool.getAvailableCount("js"));

            Context c2 = pool.acquire("js");
            assertNotNull(c2);
            pool.release("js", c2);
            assertEquals(1, pool.getCreatedCount("js"));
            assertEquals(1, pool.getAvailableCount("js"));
        }
    }

    @Test
    @DisplayName("Supports concurrent evaluation across 8 threads without context leaks")
    void testConcurrencySafetyAcross8Threads() throws Exception {
        int threads = 8;
        int poolSize = 4;
        int tasksPerThread = 15;

        try (PolyglotContextPool pool = new PolyglotContextPool(poolSize);
             PolyglotBridge bridge = new PolyglotBridge(pool)) {
            pool.preWarm("js", "python");

            ExecutorService executor = Executors.newFixedThreadPool(threads);
            CountDownLatch startGate = new CountDownLatch(1);
            List<Future<Integer>> futures = new ArrayList<>();

            for (int t = 0; t < threads; t++) {
                final int threadIdx = t;
                Callable<Integer> task = () -> {
                    startGate.await(5, TimeUnit.SECONDS);
                    int sum = 0;
                    for (int i = 0; i < tasksPerThread; i++) {
                        String lang = (i % 2 == 0) ? "js" : "python";
                        Object res = bridge.evaluate(
                                lang,
                                "a + b",
                                Map.of("a", threadIdx, "b", i)
                        );
                        sum += ((Number) res).intValue();
                    }
                    return sum;
                };
                futures.add(executor.submit(task));
            }

            startGate.countDown();
            for (Future<Integer> future : futures) {
                assertTrue(future.get(30, TimeUnit.SECONDS) >= 0);
            }
            executor.shutdown();
            assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS));

            assertEquals(poolSize, pool.getCreatedCount("js"));
            assertEquals(poolSize, pool.getAvailableCount("js"));
            assertEquals(poolSize, pool.getCreatedCount("python"));
            assertEquals(poolSize, pool.getAvailableCount("python"));
        }
    }
}
