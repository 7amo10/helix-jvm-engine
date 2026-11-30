package com.helix.core.nativeimage;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Integration test verifying the GraalVM Native Image executable ({@code helix-native}):
 * measures startup latency from {@link ProcessBuilder#start()} to first stdout byte,
 * validates rule compilation/evaluation output, and verifies exit code 0.
 */
class NativeBinaryIT {

    private static final long MAX_STARTUP_NANOS = TimeUnit.MILLISECONDS.toNanos(25);
    private static final long MAX_EVAL_NANOS = TimeUnit.MILLISECONDS.toNanos(200);

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("Resolves helix-native binary path and builds valid execute command")
    void testResolveBinaryPathAndCommandConstruction() throws IOException {
        Path ruleFile = tempDir.resolve("rule.json");
        Path contextFile = tempDir.resolve("context.json");
        Files.writeString(ruleFile, "{\"name\":\"NativeRule\",\"expression\":\"amount > 100\",\"inputSchema\":{\"amount\":\"double\"}}");
        Files.writeString(contextFile, "{\"amount\":250.0}");

        Path candidate = NativeBinaryIT.resolveNativeBinaryPath();
        assertNotNull(candidate);

        List<String> cmd = List.of(
                candidate.toString(),
                "execute",
                "-r", ruleFile.toString(),
                "-c", contextFile.toString(),
                "-q"
        );
        assertEquals("execute", cmd.get(1));
        assertTrue(cmd.contains(ruleFile.toString()));
        assertTrue(cmd.contains(contextFile.toString()));
    }

    @Test
    @DisplayName("Native binary achieves fast startup and evaluates rule cleanly with exit code 0")
    void testNativeBinaryColdStartAndRuleEvaluation() throws Exception {
        Path binary = resolveNativeBinaryPath();
        Assumptions.assumeTrue(Files.isExecutable(binary),
                "Skipping native binary execution test; binary not found at " + binary);

        Path ruleFile = tempDir.resolve("native-test-rule.json");
        Path contextFile = tempDir.resolve("native-test-context.json");
        Files.writeString(ruleFile, """
                {
                    "name": "NativeBinaryTestRule",
                    "expression": "amount > 100.0 && active == true",
                    "inputSchema": {
                        "amount": "double",
                        "active": "boolean"
                    }
                }
                """);
        Files.writeString(contextFile, """
                {
                    "amount": 250.0,
                    "active": true
                }
                """);

        // 1. Measure process startup latency (--version); min of 3 absorbs OS page-in / macOS first-exec verification
        long minStartupNanos = Long.MAX_VALUE;
        for (int i = 0; i < 3; i++) {
            ProcessResult versionResult = runProcess(binary.toAbsolutePath().toString(), "--version");
            assertEquals(0, versionResult.exitCode());
            assertTrue(versionResult.stdout().contains("Helix"));
            minStartupNanos = Math.min(minStartupNanos, versionResult.firstByteLatencyNanos());
        }
        assertTrue(minStartupNanos < MAX_STARTUP_NANOS,
                String.format("Native binary startup latency must be < 25 ms (actual: %.2f ms)",
                        minStartupNanos / 1_000_000.0));

        // 2. Verify full rule compilation + evaluation via native binary
        ProcessResult evalResult = runProcess(
                binary.toAbsolutePath().toString(),
                "execute",
                "-r", ruleFile.toAbsolutePath().toString(),
                "-c", contextFile.toAbsolutePath().toString(),
                "-o", "json"
        );
        assertEquals(0, evalResult.exitCode(),
                "Native binary exited with non-zero code; output:\n" + evalResult.stdout());
        assertTrue(evalResult.firstByteLatencyNanos() > 0, "Native binary produced no stdout output");
        assertTrue(evalResult.stdout().contains("true"),
                "Expected rule evaluation result 'true' in stdout, got:\n" + evalResult.stdout());
        assertTrue(evalResult.firstByteLatencyNanos() < MAX_EVAL_NANOS,
                String.format("Native binary rule evaluation latency must be < 200 ms (actual: %.2f ms)",
                        evalResult.firstByteLatencyNanos() / 1_000_000.0));
    }

    private static ProcessResult runProcess(String... command) throws Exception {
        ProcessBuilder pb = new ProcessBuilder(command);
        pb.redirectErrorStream(true);

        long spawnNanos = System.nanoTime();
        Process process = pb.start();

        ByteArrayOutputStream output = new ByteArrayOutputStream();
        long firstByteNanos = -1L;
        try (InputStream stdout = process.getInputStream()) {
            byte[] buf = new byte[1024];
            int read;
            while ((read = stdout.read(buf)) != -1) {
                if (firstByteNanos < 0 && read > 0) {
                    firstByteNanos = System.nanoTime();
                }
                output.write(buf, 0, read);
            }
        }

        boolean finished = process.waitFor(10, TimeUnit.SECONDS);
        assertTrue(finished, "Native binary did not exit within timeout");
        long latency = (firstByteNanos > 0) ? (firstByteNanos - spawnNanos) : -1L;
        return new ProcessResult(process.exitValue(), latency, output.toString(StandardCharsets.UTF_8));
    }

    private record ProcessResult(int exitCode, long firstByteLatencyNanos, String stdout) {}

    static Path resolveNativeBinaryPath() {
        String configured = System.getProperty("helix.native.binary");
        if (configured != null && !configured.isBlank()) {
            return Path.of(configured);
        }
        String os = System.getProperty("os.name", "").toLowerCase();
        String exeName = os.contains("win") ? "helix-native.exe" : "helix-native";
        Path localTarget = Path.of("target", exeName);
        if (Files.exists(localTarget)) {
            return localTarget;
        }
        return Path.of("engine-core", "target", exeName);
    }
}
