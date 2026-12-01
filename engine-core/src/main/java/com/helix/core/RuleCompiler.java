package com.helix.core;

import com.helix.api.CompiledRule;
import com.helix.api.ExecutionContext;
import com.helix.api.ExecutionResult;
import com.helix.api.Rule;
import com.helix.api.RuleCompilationException;
import com.helix.api.RuleExecutionException;
import com.helix.core.bytecode.AsmBytecodeGenerator;
import com.helix.core.bytecode.AsmGenerator;
import com.helix.core.bytecode.ByteBuddyGenerator;
import com.helix.core.bytecode.BytecodeGenerator;
import com.helix.core.bytecode.BytecodeOptimizer;
import com.helix.core.nativeimage.SubstrateBytecodeExecutor;
import com.helix.core.parser.RuleParser;
import com.helix.core.parser.TypeChecker;
import com.helix.core.parser.TypeContext;
import com.helix.core.parser.ast.AstBuilder;
import com.helix.core.parser.ast.BinaryOpNode;
import com.helix.core.parser.ast.ExpressionNode;
import com.helix.core.parser.ast.FunctionCallNode;
import com.helix.core.parser.ast.MethodCallNode;
import com.helix.core.parser.ast.PolyglotExpressionNode;
import com.helix.core.parser.ast.UnaryOpNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * End-to-end rule compiler orchestrating JSON parsing, AST construction, static type checking,
 * AST optimization, and dynamic bytecode generation.
 */
public class RuleCompiler {

    private static final Logger log = LoggerFactory.getLogger(RuleCompiler.class);

    public static final String EXECUTION_PROFILE_PROPERTY = "helix.execution.profile";
    public static final String NATIVE_PROFILE = "native";

    public enum GeneratorType {
        BYTE_BUDDY,
        ASM,
        SUBSTRATE
    }

    private final RuleParser ruleParser;
    private final AstBuilder astBuilder;
    private final BytecodeOptimizer bytecodeOptimizer;
    private final GeneratorType defaultGeneratorType;
    private final boolean profilingEnabled;

    public RuleCompiler() {
        this(isNativeProfileActive() ? GeneratorType.SUBSTRATE : GeneratorType.BYTE_BUDDY, false);
    }

    /**
     * Checks whether the Helix native execution profile is active via {@code helix.execution.profile=native}
     * or GraalVM native-image runtime flags.
     *
     * @return true if running under native AOT profile
     */
    public static boolean isNativeProfileActive() {
        String profile = System.getProperty(EXECUTION_PROFILE_PROPERTY);
        if (NATIVE_PROFILE.equalsIgnoreCase(profile)) {
            return true;
        }
        String imageCode = System.getProperty("org.graalvm.nativeimage.imagecode");
        return imageCode != null && !imageCode.isBlank();
    }

    public RuleCompiler(GeneratorType defaultGeneratorType) {
        this(defaultGeneratorType, false);
    }

    public RuleCompiler(GeneratorType defaultGeneratorType, boolean profilingEnabled) {
        this.ruleParser = new RuleParser();
        this.astBuilder = new AstBuilder();
        this.bytecodeOptimizer = new BytecodeOptimizer(true);
        this.defaultGeneratorType = Objects.requireNonNull(defaultGeneratorType, "defaultGeneratorType cannot be null");
        this.profilingEnabled = profilingEnabled;
    }

    /**
     * Compiles a raw JSON rule string into an executable {@link CompiledRule}.
     *
     * @param jsonRule JSON rule payload
     * @return compiled rule instance
     * @throws RuleCompilationException if compilation fails at any pipeline stage
     */
    public CompiledRule compile(String jsonRule) throws RuleCompilationException {
        return compile(jsonRule, defaultGeneratorType);
    }

    /**
     * Compiles a raw JSON rule string using a specified {@link GeneratorType}.
     *
     * @param jsonRule      JSON rule payload
     * @param generatorType bytecode generator strategy
     * @return compiled rule instance
     * @throws RuleCompilationException if compilation fails at any stage
     */
    public CompiledRule compile(String jsonRule, GeneratorType generatorType) throws RuleCompilationException {
        long parseStart = System.nanoTime();
        Rule rule;
        try {
            rule = ruleParser.parse(jsonRule);
        } catch (Exception e) {
            throw new RuleCompilationException("Rule compilation failed during JSON parsing stage: " + e.getMessage(), e);
        }
        long parseTime = System.nanoTime() - parseStart;

        return compileRule(rule, generatorType, parseTime);
    }

    /**
     * Compiles a pre-parsed {@link Rule} object into an executable {@link CompiledRule}.
     *
     * @param rule rule definition
     * @return compiled rule instance
     * @throws RuleCompilationException if compilation fails
     */
    public CompiledRule compile(Rule rule) throws RuleCompilationException {
        return compile(rule, defaultGeneratorType);
    }

    public CompiledRule compile(Rule rule, GeneratorType generatorType) throws RuleCompilationException {
        return compileRule(rule, generatorType, 0L);
    }

    private CompiledRule compileRule(Rule rule, GeneratorType generatorType, long parseTimeNanos) throws RuleCompilationException {
        Objects.requireNonNull(rule, "rule cannot be null");
        Objects.requireNonNull(generatorType, "generatorType cannot be null");

        // Stage 2: AST Construction
        long astStart = System.nanoTime();
        ExpressionNode astRoot;
        try {
            astRoot = astBuilder.buildAst(rule.getExpression());
        } catch (Exception e) {
            throw new RuleCompilationException("Rule compilation failed during AST building stage for rule '" + rule.getName() + "': " + e.getMessage(), e);
        }
        long astTime = System.nanoTime() - astStart;

        // Stage 3: Type Checking
        long typeCheckStart = System.nanoTime();
        try {
            TypeContext typeContext = new TypeContext(rule.getInputSchema());
            TypeChecker typeChecker = new TypeChecker(typeContext);
            typeChecker.check(astRoot);
        } catch (Exception e) {
            throw new RuleCompilationException("Rule compilation failed during type checking stage for rule '" + rule.getName() + "': " + e.getMessage(), e);
        }
        long typeCheckTime = System.nanoTime() - typeCheckStart;

        // Stage 4: Bytecode Optimization
        long optStart = System.nanoTime();
        ExpressionNode optimizedAst = bytecodeOptimizer.optimize(astRoot);
        long optTime = System.nanoTime() - optStart;

        // Stage 5: Bytecode Generation
        long genStart = System.nanoTime();
        CompiledRule compiledRule;
        try {
            BytecodeGenerator generator = selectGenerator(generatorType);
            compiledRule = generator.generate(rule, optimizedAst);
        } catch (Exception e) {
            throw new RuleCompilationException("Rule compilation failed during bytecode generation stage for rule '" + rule.getName() + "': " + e.getMessage(), e);
        }
        long genTime = System.nanoTime() - genStart;

        CompilationMetrics metrics = new CompilationMetrics(parseTimeNanos, astTime, typeCheckTime, optTime, genTime);
        log.info("Successfully compiled rule '{}' using {} generator. Metrics: {}", rule.getName(), generatorType, metrics);

        Set<String> polyglotLanguages = collectPolyglotLanguages(optimizedAst);
        if (!polyglotLanguages.isEmpty()) {
            String tag = String.join(",", polyglotLanguages);
            Map<String, String> metadata = Map.of(
                    "polyglot-extension", tag,
                    "vectorizable", "false"
            );
            log.debug("Tagged rule '{}' with polyglot-extension={}", rule.getName(), tag);
            return new MetadataTaggedCompiledRule(compiledRule, metadata);
        }

        return compiledRule;
    }

    private static Set<String> collectPolyglotLanguages(ExpressionNode node) {
        Set<String> languages = new LinkedHashSet<>();
        collectPolyglotLanguages(node, languages);
        return languages;
    }

    private static void collectPolyglotLanguages(ExpressionNode node, Set<String> languages) {
        if (node == null) {
            return;
        }
        if (node instanceof PolyglotExpressionNode poly) {
            languages.add(poly.getLanguage());
        } else if (node instanceof BinaryOpNode b) {
            collectPolyglotLanguages(b.getLeft(), languages);
            collectPolyglotLanguages(b.getRight(), languages);
        } else if (node instanceof UnaryOpNode u) {
            collectPolyglotLanguages(u.getOperand(), languages);
        } else if (node instanceof MethodCallNode m) {
            collectPolyglotLanguages(m.getTarget(), languages);
            for (ExpressionNode arg : m.getArguments()) {
                collectPolyglotLanguages(arg, languages);
            }
        } else if (node instanceof FunctionCallNode f) {
            for (ExpressionNode arg : f.getArguments()) {
                collectPolyglotLanguages(arg, languages);
            }
        }
    }

    private static final class MetadataTaggedCompiledRule implements CompiledRule {
        private final CompiledRule delegate;
        private final Map<String, String> metadata;

        private MetadataTaggedCompiledRule(CompiledRule delegate, Map<String, String> metadata) {
            this.delegate = delegate;
            this.metadata = metadata;
        }

        @Override
        public String getName() {
            return delegate.getName();
        }

        @Override
        public String getVersion() {
            return delegate.getVersion();
        }

        @Override
        public ExecutionResult execute(ExecutionContext context) throws RuleExecutionException {
            return delegate.execute(context);
        }

        @Override
        public Map<String, String> getMetadata() {
            return metadata;
        }
    }

    private BytecodeGenerator selectGenerator(GeneratorType generatorType) {
        if (isNativeProfileActive() || generatorType == GeneratorType.SUBSTRATE) {
            return new SubstrateBytecodeExecutor();
        }
        return switch (generatorType) {
            case BYTE_BUDDY -> new ByteBuddyGenerator();
            case ASM -> new AsmBytecodeGenerator(profilingEnabled);
            case SUBSTRATE -> new SubstrateBytecodeExecutor();
        };
    }

    public GeneratorType getDefaultGeneratorType() {
        return defaultGeneratorType;
    }

    public boolean isProfilingEnabled() {
        return profilingEnabled;
    }

    public BytecodeOptimizer getBytecodeOptimizer() {
        return bytecodeOptimizer;
    }
}
