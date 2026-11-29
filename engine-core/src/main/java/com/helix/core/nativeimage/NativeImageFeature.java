package com.helix.core.nativeimage;

import com.helix.core.RuleCompiler;
import org.graalvm.nativeimage.hosted.Feature;
import org.graalvm.nativeimage.hosted.RuntimeReflection;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;

/**
 * GraalVM Native Image {@link Feature} hook that configures Helix for AOT compilation:
 * activates the {@code native} execution profile (replacing runtime ByteBuddy/ASM generation
 * with {@link SubstrateBytecodeExecutor}) and registers core engine types for runtime reflection.
 */
public class NativeImageFeature implements Feature {

    private static final Logger log = LoggerFactory.getLogger(NativeImageFeature.class);

    private static final List<String> ENGINE_REFLECTION_TARGETS = List.of(
            "com.helix.api.ExecutionContext",
            "com.helix.api.ExecutionResult",
            "com.helix.api.Rule",
            "com.helix.api.CompiledRule",
            "com.helix.api.RuleEngine",
            "com.helix.core.parser.RuleSchema",
            "com.helix.core.batch.BatchDispatcher",
            "com.helix.core.batch.BatchDispatcher$DispatchResult",
            "com.helix.core.batch.BatchDispatcher$EvaluationMode",
            "com.helix.core.nativeimage.SubstrateBytecodeExecutor",
            "com.helix.core.nativeimage.SubstrateBytecodeExecutor$SubstrateCompiledRule"
    );

    @Override
    public String getDescription() {
        return "HelixNativeImageFeature";
    }

    @Override
    public void duringSetup(DuringSetupAccess access) {
        System.setProperty(RuleCompiler.EXECUTION_PROFILE_PROPERTY, RuleCompiler.NATIVE_PROFILE);
        log.info("HelixNativeImageFeature: activated {}={}",
                RuleCompiler.EXECUTION_PROFILE_PROPERTY, RuleCompiler.NATIVE_PROFILE);
    }

    @Override
    public void beforeAnalysis(BeforeAnalysisAccess access) {
        for (String className : ENGINE_REFLECTION_TARGETS) {
            Class<?> clazz = access.findClassByName(className);
            if (clazz != null) {
                RuntimeReflection.register(clazz);
                RuntimeReflection.register(clazz.getDeclaredConstructors());
                RuntimeReflection.register(clazz.getDeclaredMethods());
                RuntimeReflection.register(clazz.getDeclaredFields());
            }
        }
        log.info("HelixNativeImageFeature: registered {} core engine types for native reflection",
                ENGINE_REFLECTION_TARGETS.size());
    }

    /**
     * Returns the core engine class names registered for GraalVM Native Image reflection.
     *
     * @return immutable list of fully qualified class names
     */
    public static List<String> getEngineReflectionTargets() {
        return ENGINE_REFLECTION_TARGETS;
    }
}
