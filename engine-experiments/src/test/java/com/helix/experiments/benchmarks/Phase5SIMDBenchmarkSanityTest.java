package com.helix.experiments.benchmarks;

import com.helix.core.batch.BatchDispatcher;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

public class Phase5SIMDBenchmarkSanityTest {

    @Test
    void testSimdBatchBenchmarkIsInstantiableAndParityHolds() throws Exception {
        SIMDBatchBenchmark benchmark = new SIMDBatchBenchmark();
        for (int size : new int[]{8, 64, 200, 1000}) {
            benchmark.batchSize = size;
            benchmark.setup();

            BatchDispatcher.DispatchResult simdResult = benchmark.benchmarkSimdBatch();
            BatchDispatcher.DispatchResult scalarResult = benchmark.benchmarkScalarBatch();
            boolean[] kernelResult = benchmark.benchmarkSimdVectorizedKernel();

            assertNotNull(simdResult);
            assertNotNull(scalarResult);
            assertNotNull(kernelResult);
            assertEquals(size, simdResult.getBatchSize());
            assertEquals(size, scalarResult.getBatchSize());
            assertEquals(size, kernelResult.length);
            assertArrayEquals(scalarResult.results(), simdResult.results(),
                    "SIMD and scalar benchmark paths must produce bit-exact results for batch size " + size);
            assertArrayEquals(scalarResult.results(), kernelResult,
                    "SIMD kernel and scalar paths must produce bit-exact results for batch size " + size);
            benchmark.tearDown();

            if (BatchDispatcher.isSimdCapable()) {
                assertEquals(BatchDispatcher.EvaluationMode.SIMD, simdResult.evaluationMode());
            }
            assertEquals(BatchDispatcher.EvaluationMode.SCALAR, scalarResult.evaluationMode());
        }
    }

    @Test
    void testVectorizabilityClassifierBenchmarkIsInstantiable() throws Exception {
        assertDoesNotThrow(() -> {
            VectorizabilityClassifierBenchmark benchmark = new VectorizabilityClassifierBenchmark();
            benchmark.setup();
            assertTrue(benchmark.benchmarkClassifyVectorizableAst());
            assertFalse(benchmark.benchmarkClassifyNonVectorizableAst());
            assertTrue(benchmark.benchmarkClassifyCompiledRuleCached());
            assertFalse(benchmark.benchmarkExtractReferencedFields().isEmpty());
        });
    }

    @Test
    void testColumnExtractorBenchmarkIsInstantiable() throws Exception {
        assertDoesNotThrow(() -> {
            ColumnExtractorBenchmark benchmark = new ColumnExtractorBenchmark();
            benchmark.setup();
            assertEquals(5, benchmark.benchmarkExtract200Contexts5Fields());
        });
    }

    @Test
    void testNativeImageStartupBenchmarkIsInstantiableAndComputesPercentiles() throws Exception {
        NativeImageStartupBenchmark benchmark = new NativeImageStartupBenchmark();
        benchmark.setup();
        double latencyMs = benchmark.benchmarkNativeColdStartMs();
        assertTrue(latencyMs >= 0.0);

        double[] samples = new double[NativeImageStartupBenchmark.DEFAULT_ITERATIONS];
        for (int i = 0; i < samples.length; i++) {
            samples[i] = 2.0 + (i * 0.1);
        }
        NativeImageStartupBenchmark.StartupPercentiles percentiles =
                NativeImageStartupBenchmark.computePercentiles(samples);
        assertEquals(50, percentiles.iterations());
        assertTrue(percentiles.p50Ms() < NativeImageStartupBenchmark.P50_THRESHOLD_MS);
        assertTrue(percentiles.p95Ms() >= percentiles.p50Ms());
        assertTrue(percentiles.p99Ms() >= percentiles.p95Ms());
        assertDoesNotThrow(() -> NativeImageStartupBenchmark.assertP50Under10Ms(percentiles));
    }

    @Test
    void testPolyglotContextPoolBenchmarkIsInstantiableAndEvaluates() {
        PolyglotContextPoolBenchmark benchmark = new PolyglotContextPoolBenchmark();
        benchmark.setup();
        try {
            assertNotNull(benchmark.benchmarkAcquireReleaseJs());
            assertNotNull(benchmark.benchmarkAcquireReleasePython());
            assertEquals(225.0, ((Number) benchmark.benchmarkWarmJsEvaluation()).doubleValue(), 1e-9);
            assertEquals(225.0, ((Number) benchmark.benchmarkWarmPythonEvaluation()).doubleValue(), 1e-9);
        } finally {
            benchmark.tearDown();
        }
    }
}
