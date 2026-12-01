package com.helix.experiments.benchmarks;

import com.helix.HelixApplication;
import org.openjdk.jmh.annotations.*;
import picocli.CommandLine;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * JMH benchmark and 50-iteration percentile harness measuring GraalVM Native Image
 * ({@code helix-native}) cold-start latency from {@link ProcessBuilder#start()} to
 * first stdout byte, reporting p50, p95, and p99 latencies and asserting p50 &lt; 10 ms.
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@Warmup(iterations = 1, time = 1)
@Measurement(iterations = 2, time = 1)
@State(Scope.Thread)
@Fork(0)
public class NativeImageStartupBenchmark {

    public static final int DEFAULT_ITERATIONS = 50;
    public static final double P50_THRESHOLD_MS = 10.0;

    private Path nativeBinary;
    private boolean nativeBinaryAvailable;

    @Setup
    public void setup() {
        this.nativeBinary = resolveNativeBinaryPath();
        this.nativeBinaryAvailable = nativeBinary != null && Files.isExecutable(nativeBinary);
    }

    /**
     * Benchmarks process cold-start latency when {@code helix-native} is available,
     * falling back to in-process CLI initialization in JVM-only benchmark environments.
     *
     * @return startup latency in milliseconds
     * @throws Exception if process execution fails
     */
    @Benchmark
    public double benchmarkNativeColdStartMs() throws Exception {
        if (nativeBinaryAvailable) {
            return measureSingleProcessStartMs(nativeBinary);
        }
        long start = System.nanoTime();
        CommandLine cmd = new CommandLine(new HelixApplication());
        cmd.parseArgs("--version");
        return (System.nanoTime() - start) / 1_000_000.0;
    }

    /**
     * Spawns {@code binary --version} via {@link ProcessBuilder} for {@code iterations} runs
     * and computes p50, p95, and p99 startup latencies in milliseconds.
     *
     * @param binary     path to executable {@code helix-native} binary
     * @param iterations number of cold-start process spawns (e.g. 50)
     * @return percentile summary
     * @throws Exception if process execution fails
     */
    public static StartupPercentiles measureProcessStartupPercentiles(Path binary, int iterations) throws Exception {
        if (binary == null || !Files.isExecutable(binary)) {
            throw new IllegalArgumentException("Native binary is not executable: " + binary);
        }
        if (iterations <= 0) {
            throw new IllegalArgumentException("iterations must be > 0, got " + iterations);
        }

        // One OS page-in warm-up so page-cache cold-load doesn't skew steady-state process spawn
        measureSingleProcessStartMs(binary);

        double[] samplesMs = new double[iterations];
        for (int i = 0; i < iterations; i++) {
            samplesMs[i] = measureSingleProcessStartMs(binary);
        }
        return computePercentiles(samplesMs);
    }

    /**
     * Computes p50, p95, and p99 percentiles from raw latency samples in milliseconds.
     *
     * @param samplesMs latency samples in milliseconds
     * @return computed {@link StartupPercentiles}
     */
    public static StartupPercentiles computePercentiles(double[] samplesMs) {
        if (samplesMs == null || samplesMs.length == 0) {
            throw new IllegalArgumentException("samplesMs cannot be null or empty");
        }
        double[] sorted = Arrays.copyOf(samplesMs, samplesMs.length);
        Arrays.sort(sorted);
        double p50 = percentile(sorted, 0.50);
        double p95 = percentile(sorted, 0.95);
        double p99 = percentile(sorted, 0.99);
        return new StartupPercentiles(p50, p95, p99, sorted.length);
    }

    /**
     * Asserts that the measured p50 cold-start latency is strictly below {@value #P50_THRESHOLD_MS} ms.
     *
     * @param percentiles measured startup percentiles
     */
    public static void assertP50Under10Ms(StartupPercentiles percentiles) {
        if (percentiles.p50Ms() >= P50_THRESHOLD_MS) {
            throw new AssertionError(String.format(
                    "Native binary p50 startup latency must be < %.1f ms (actual p50=%.2f ms, p95=%.2f ms, p99=%.2f ms)",
                    P50_THRESHOLD_MS, percentiles.p50Ms(), percentiles.p95Ms(), percentiles.p99Ms()));
        }
    }

    public boolean isNativeBinaryAvailable() {
        return nativeBinaryAvailable;
    }

    public Path getNativeBinary() {
        return nativeBinary;
    }

    static double measureSingleProcessStartMs(Path binary) throws IOException, InterruptedException {
        ProcessBuilder pb = new ProcessBuilder(binary.toAbsolutePath().toString(), "--version");
        pb.redirectErrorStream(true);

        long spawnNanos = System.nanoTime();
        Process process = pb.start();

        long firstByteNanos = -1L;
        try (InputStream stdout = process.getInputStream()) {
            byte[] buf = new byte[256];
            int read;
            while ((read = stdout.read(buf)) != -1) {
                if (firstByteNanos < 0 && read > 0) {
                    firstByteNanos = System.nanoTime();
                }
            }
        }

        boolean finished = process.waitFor(10, TimeUnit.SECONDS);
        if (!finished || process.exitValue() != 0) {
            throw new IllegalStateException("Native binary --version failed with exit code " + process.exitValue());
        }
        long elapsedNanos = (firstByteNanos > 0 ? firstByteNanos : System.nanoTime()) - spawnNanos;
        return elapsedNanos / 1_000_000.0;
    }

    private static double percentile(double[] sorted, double p) {
        int index = (int) Math.ceil(p * sorted.length) - 1;
        int clamped = Math.max(0, Math.min(sorted.length - 1, index));
        return sorted[clamped];
    }

    static Path resolveNativeBinaryPath() {
        String configured = System.getProperty("helix.native.binary");
        if (configured != null && !configured.isBlank()) {
            return Path.of(configured);
        }
        String os = System.getProperty("os.name", "").toLowerCase();
        String exeName = os.contains("win") ? "helix-native.exe" : "helix-native";

        List<Path> candidates = List.of(
                Path.of("engine-core", "target", exeName),
                Path.of("..", "engine-core", "target", exeName),
                Path.of("target", exeName)
        );
        for (Path candidate : candidates) {
            if (Files.isExecutable(candidate)) {
                return candidate;
            }
        }
        return candidates.get(0);
    }

    public static void main(String[] args) throws Exception {
        Path binary = resolveNativeBinaryPath();
        if (!Files.isExecutable(binary)) {
            System.out.println("Native binary not found at " + binary + "; skipping 50-iteration spawn.");
            return;
        }
        StartupPercentiles stats = measureProcessStartupPercentiles(binary, DEFAULT_ITERATIONS);
        System.out.printf("NativeImageStartupBenchmark (%d iterations): p50=%.2f ms, p95=%.2f ms, p99=%.2f ms%n",
                stats.iterations(), stats.p50Ms(), stats.p95Ms(), stats.p99Ms());
        assertP50Under10Ms(stats);
    }

    /**
     * Cold-start latency percentile summary in milliseconds.
     *
     * @param p50Ms      50th percentile latency in ms
     * @param p95Ms      95th percentile latency in ms
     * @param p99Ms      99th percentile latency in ms
     * @param iterations sample count
     */
    public record StartupPercentiles(double p50Ms, double p95Ms, double p99Ms, int iterations) {
    }
}
