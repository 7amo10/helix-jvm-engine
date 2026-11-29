package com.helix.maven;

import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.plugins.annotations.ResolutionScope;
import org.apache.maven.project.MavenProject;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

/**
 * Maven goal ({@code helix:native-hints}) that executes representative Helix rule compilation
 * and evaluation under the GraalVM tracing agent ({@code -agentlib:native-image-agent}) to
 * generate and update GraalVM Native Image reachability metadata files.
 */
@Mojo(
        name = "native-hints",
        defaultPhase = LifecyclePhase.PROCESS_CLASSES,
        requiresDependencyResolution = ResolutionScope.COMPILE_PLUS_RUNTIME,
        threadSafe = true
)
public class NativeHintsMojo extends AbstractMojo {

    private static final List<String> METADATA_FILES = List.of(
            "reflect-config.json",
            "resource-config.json",
            "proxy-config.json",
            "jni-config.json",
            "serialization-config.json"
    );

    /**
     * Target directory where GraalVM native-image JSON metadata files will be written.
     */
    @Parameter(
            property = "helix.nativeHints.outputDirectory",
            defaultValue = "${project.basedir}/src/main/resources/META-INF/native-image",
            required = true
    )
    private File outputDirectory;

    /**
     * Skips execution of this goal when set to true.
     */
    @Parameter(property = "helix.nativeHints.skip", defaultValue = "false")
    private boolean skip;

    /**
     * When true, runs the representative rule probe in-process and writes baseline metadata
     * without requiring a GraalVM native-image-agent binary.
     */
    @Parameter(property = "helix.nativeHints.dryRun", defaultValue = "false")
    private boolean dryRun;

    /**
     * Java executable used to launch the forked tracing agent JVM.
     */
    @Parameter(property = "helix.nativeHints.javaExecutable", defaultValue = "java")
    private String javaExecutable = "java";

    /**
     * Optional extra comma-separated options appended to {@code -agentlib:native-image-agent}.
     */
    @Parameter(property = "helix.nativeHints.agentOptions")
    private String agentOptions;

    /**
     * Representative rule expressions evaluated during metadata collection.
     */
    @Parameter(property = "helix.nativeHints.ruleExpressions")
    private List<String> ruleExpressions = new ArrayList<>();

    @Parameter(defaultValue = "${project}", readonly = true, required = true)
    private MavenProject project;

    @Override
    public void execute() throws MojoExecutionException {
        if (skip) {
            getLog().info("Skipping helix:native-hints execution (skip=true).");
            return;
        }

        validateOutputDirectory();
        ensureOutputDirectoryExists();

        if (dryRun) {
            getLog().info("Running helix:native-hints in dry-run mode; outputting metadata to "
                    + outputDirectory.getAbsolutePath());
            try {
                NativeHintsProbeRunner.executeProbe(effectiveExpressions());
                writeBaselineMetadata();
            } catch (Exception e) {
                throw new MojoExecutionException("Failed to execute native-hints dry-run probe", e);
            }
            return;
        }

        String classpath = resolveClasspath();
        List<String> command = buildAgentCommand(classpath);
        getLog().info("Launching GraalVM native-image-agent probe: " + String.join(" ", command));

        try {
            ProcessBuilder pb = new ProcessBuilder(command);
            pb.inheritIO();
            Process process = pb.start();
            int exitCode = process.waitFor();
            if (exitCode != 0) {
                throw new MojoExecutionException(
                        "GraalVM native-image-agent probe exited with non-zero code: " + exitCode);
            }
        } catch (IOException e) {
            throw new MojoExecutionException("Failed to launch native-image-agent JVM process", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new MojoExecutionException("Interrupted while waiting for native-image-agent probe", e);
        }
    }

    /**
     * Validates that {@code outputDirectory} is configured and does not point to an existing regular file.
     *
     * @throws MojoExecutionException if validation fails
     */
    public void validateOutputDirectory() throws MojoExecutionException {
        if (outputDirectory == null) {
            throw new MojoExecutionException("outputDirectory parameter must not be null");
        }
        if (outputDirectory.exists() && !outputDirectory.isDirectory()) {
            throw new MojoExecutionException(
                    "outputDirectory exists but is not a directory: " + outputDirectory.getAbsolutePath());
        }
    }

    private void ensureOutputDirectoryExists() throws MojoExecutionException {
        if (!outputDirectory.exists() && !outputDirectory.mkdirs()) {
            throw new MojoExecutionException(
                    "Unable to create outputDirectory: " + outputDirectory.getAbsolutePath());
        }
    }

    /**
     * Builds the JVM command line for running {@link NativeHintsProbeRunner} under
     * {@code -agentlib:native-image-agent}.
     *
     * @param classpath runtime classpath string
     * @return command token list
     */
    public List<String> buildAgentCommand(String classpath) {
        List<String> cmd = new ArrayList<>();
        cmd.add((javaExecutable != null && !javaExecutable.isBlank()) ? javaExecutable : "java");
        cmd.add("--enable-preview");
        cmd.add("--add-modules=jdk.incubator.vector");

        StringBuilder agentArg = new StringBuilder("-agentlib:native-image-agent=config-output-dir=")
                .append(outputDirectory.getAbsolutePath());
        if (agentOptions != null && !agentOptions.isBlank()) {
            agentArg.append(',').append(agentOptions.trim());
        }
        cmd.add(agentArg.toString());

        if (classpath != null && !classpath.isBlank()) {
            cmd.add("-cp");
            cmd.add(classpath);
        }

        cmd.add(NativeHintsProbeRunner.class.getName());
        cmd.addAll(effectiveExpressions());
        return cmd;
    }

    private void writeBaselineMetadata() throws IOException {
        Path targetDir = outputDirectory.toPath();
        ClassLoader cl = NativeHintsMojo.class.getClassLoader();
        for (String fileName : METADATA_FILES) {
            Path targetFile = targetDir.resolve(fileName);
            try (InputStream is = cl.getResourceAsStream("META-INF/native-image/" + fileName)) {
                if (is != null) {
                    Files.copy(is, targetFile, StandardCopyOption.REPLACE_EXISTING);
                } else if (!Files.exists(targetFile)) {
                    String emptyContent = fileName.equals("resource-config.json")
                            ? "{\"resources\":{\"includes\":[]}}\n"
                            : (fileName.equals("serialization-config.json") ? "{\"types\":[]}\n" : "[]\n");
                    Files.writeString(targetFile, emptyContent);
                }
            }
        }
    }

    private List<String> effectiveExpressions() {
        if (ruleExpressions != null && !ruleExpressions.isEmpty()) {
            return ruleExpressions;
        }
        return List.of(
                "amount > 1000.0 && riskScore < 0.5",
                "(velocity * 2.0 + weight) >= 500.0"
        );
    }

    private String resolveClasspath() throws MojoExecutionException {
        if (project == null) {
            return System.getProperty("java.class.path", "");
        }
        try {
            List<String> elements = project.getRuntimeClasspathElements();
            return String.join(File.pathSeparator, elements);
        } catch (Exception e) {
            throw new MojoExecutionException("Failed to resolve project runtime classpath", e);
        }
    }

    public File getOutputDirectory() {
        return outputDirectory;
    }

    public void setOutputDirectory(File outputDirectory) {
        this.outputDirectory = outputDirectory;
    }

    public boolean isSkip() {
        return skip;
    }

    public void setSkip(boolean skip) {
        this.skip = skip;
    }

    public boolean isDryRun() {
        return dryRun;
    }

    public void setDryRun(boolean dryRun) {
        this.dryRun = dryRun;
    }

    public String getJavaExecutable() {
        return javaExecutable;
    }

    public void setJavaExecutable(String javaExecutable) {
        this.javaExecutable = javaExecutable;
    }

    public String getAgentOptions() {
        return agentOptions;
    }

    public void setAgentOptions(String agentOptions) {
        this.agentOptions = agentOptions;
    }

    public List<String> getRuleExpressions() {
        return ruleExpressions;
    }

    public void setRuleExpressions(List<String> ruleExpressions) {
        this.ruleExpressions = ruleExpressions != null ? ruleExpressions : new ArrayList<>();
    }
}
