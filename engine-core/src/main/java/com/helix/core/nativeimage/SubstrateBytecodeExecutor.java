package com.helix.core.nativeimage;

import com.helix.api.CompiledRule;
import com.helix.api.ExecutionContext;
import com.helix.api.ExecutionResult;
import com.helix.api.Rule;
import com.helix.core.bytecode.AstEvaluator;
import com.helix.core.bytecode.BytecodeGenerationException;
import com.helix.core.bytecode.BytecodeGenerator;
import com.helix.core.parser.ast.ExpressionNode;

import java.util.Objects;

/**
 * AOT-compatible {@link BytecodeGenerator} replacement for GraalVM Native Image execution.
 * Instead of emitting and loading JVM bytecode at runtime via ByteBuddy or ASM,
 * produces a {@link CompiledRule} backed directly by {@link AstEvaluator} interpretation.
 */
public class SubstrateBytecodeExecutor implements BytecodeGenerator {

    @Override
    public CompiledRule generate(Rule rule, ExpressionNode astRoot) throws BytecodeGenerationException {
        Objects.requireNonNull(rule, "rule cannot be null");
        Objects.requireNonNull(astRoot, "astRoot cannot be null");
        return new SubstrateCompiledRule(rule.getName(), rule.getVersion(), astRoot);
    }

    /**
     * Evaluates an AST expression directly against an {@link ExecutionContext} using
     * {@link AstEvaluator}.
     *
     * @param astRoot AST root node
     * @param context execution context
     * @return execution result capturing value, timing, and any error
     */
    public ExecutionResult evaluate(ExpressionNode astRoot, ExecutionContext context) {
        Objects.requireNonNull(astRoot, "astRoot cannot be null");
        ExecutionContext effectiveCtx = (context != null) ? context : new ExecutionContext();
        long startTime = System.nanoTime();
        try {
            AstEvaluator evaluator = new AstEvaluator(effectiveCtx);
            Object value = evaluator.evaluate(astRoot);
            long duration = System.nanoTime() - startTime;
            return ExecutionResult.success(value, duration);
        } catch (Exception e) {
            long duration = System.nanoTime() - startTime;
            return ExecutionResult.failure(e, duration);
        }
    }

    /**
     * AOT-safe {@link CompiledRule} implementation delegating execution to {@link AstEvaluator}.
     */
    public static final class SubstrateCompiledRule implements CompiledRule {

        private final String name;
        private final String version;
        private final ExpressionNode astRoot;

        public SubstrateCompiledRule(String name, String version, ExpressionNode astRoot) {
            this.name = Objects.requireNonNull(name, "name cannot be null");
            this.version = Objects.requireNonNull(version, "version cannot be null");
            this.astRoot = Objects.requireNonNull(astRoot, "astRoot cannot be null");
        }

        @Override
        public String getName() {
            return name;
        }

        @Override
        public String getVersion() {
            return version;
        }

        public ExpressionNode getAstRoot() {
            return astRoot;
        }

        @Override
        public ExecutionResult execute(ExecutionContext context) {
            ExecutionContext effectiveCtx = (context != null) ? context : new ExecutionContext();
            long startTime = System.nanoTime();
            try {
                AstEvaluator evaluator = new AstEvaluator(effectiveCtx);
                Object result = evaluator.evaluate(astRoot);
                long duration = System.nanoTime() - startTime;
                return ExecutionResult.success(result, duration);
            } catch (Exception e) {
                long duration = System.nanoTime() - startTime;
                return ExecutionResult.failure(e, duration);
            }
        }
    }
}
