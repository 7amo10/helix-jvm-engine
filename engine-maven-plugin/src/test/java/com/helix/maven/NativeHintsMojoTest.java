package com.helix.maven;

import org.apache.maven.plugin.MojoExecutionException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class NativeHintsMojoTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("Should instantiate NativeHintsMojo and bind configuration parameters cleanly")
    void testConfigurationBindingAndDefaults() {
        NativeHintsMojo mojo = new NativeHintsMojo();
        File outDir = tempDir.resolve("META-INF/native-image").toFile();

        mojo.setOutputDirectory(outDir);
        mojo.setSkip(false);
        mojo.setDryRun(true);
        mojo.setJavaExecutable("java");
        mojo.setAgentOptions("experimental-class-define-support");
        mojo.setRuleExpressions(List.of("amount > 1000.0 && riskScore < 0.5"));

        assertEquals(outDir, mojo.getOutputDirectory());
        assertFalse(mojo.isSkip());
        assertTrue(mojo.isDryRun());
        assertEquals("java", mojo.getJavaExecutable());
        assertEquals("experimental-class-define-support", mojo.getAgentOptions());
        assertEquals(1, mojo.getRuleExpressions().size());
    }

    @Test
    @DisplayName("Should fail validation if outputDirectory is null or points to a regular file")
    void testOutputDirectoryValidation() throws Exception {
        NativeHintsMojo mojo = new NativeHintsMojo();
        mojo.setOutputDirectory(null);
        assertThrows(MojoExecutionException.class, mojo::validateOutputDirectory);

        Path regularFile = tempDir.resolve("not-a-directory.txt");
        Files.writeString(regularFile, "invalid");
        mojo.setOutputDirectory(regularFile.toFile());
        assertThrows(MojoExecutionException.class, mojo::validateOutputDirectory);
    }

    @Test
    @DisplayName("Should create missing output directory and emit all five native-image metadata files in dry-run mode")
    void testDryRunGeneratesAllFiveMetadataFiles() throws Exception {
        NativeHintsMojo mojo = new NativeHintsMojo();
        File outDir = tempDir.resolve("META-INF/native-image").toFile();
        assertFalse(outDir.exists());

        mojo.setOutputDirectory(outDir);
        mojo.setDryRun(true);
        mojo.setRuleExpressions(List.of("amount >= 500.0 && velocity > 3.0"));

        mojo.execute();

        assertTrue(outDir.exists() && outDir.isDirectory());
        assertTrue(new File(outDir, "reflect-config.json").exists());
        assertTrue(new File(outDir, "resource-config.json").exists());
        assertTrue(new File(outDir, "proxy-config.json").exists());
        assertTrue(new File(outDir, "jni-config.json").exists());
        assertTrue(new File(outDir, "serialization-config.json").exists());
    }

    @Test
    @DisplayName("Should skip execution cleanly when skip=true")
    void testSkipExecution() throws Exception {
        NativeHintsMojo mojo = new NativeHintsMojo();
        File outDir = tempDir.resolve("skipped-dir").toFile();
        mojo.setOutputDirectory(outDir);
        mojo.setSkip(true);

        mojo.execute();

        assertFalse(outDir.exists(), "Output directory should not be created when skip=true");
    }

    @Test
    @DisplayName("Should construct valid GraalVM tracing agent JVM command")
    void testBuildAgentCommand() {
        NativeHintsMojo mojo = new NativeHintsMojo();
        File outDir = tempDir.resolve("META-INF/native-image").toFile();
        mojo.setOutputDirectory(outDir);
        mojo.setJavaExecutable("java");

        List<String> cmd = mojo.buildAgentCommand("com.helix:engine-core.jar");
        assertTrue(cmd.get(0).equals("java"));
        assertTrue(cmd.stream().anyMatch(arg -> arg.startsWith("-agentlib:native-image-agent=config-output-dir=")));
        assertTrue(cmd.contains("--enable-preview"));
        assertTrue(cmd.contains("--add-modules=jdk.incubator.vector"));
    }
}
