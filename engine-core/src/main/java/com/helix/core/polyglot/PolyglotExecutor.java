package com.helix.core.polyglot;

import com.helix.api.ExecutionContext;

import java.util.Collections;
import java.util.Map;

/**
 * Shared runtime dispatcher used by {@link com.helix.core.bytecode.AstEvaluator}
 * and {@link com.helix.core.bytecode.AsmBytecodeGenerator} to evaluate
 * {@link com.helix.core.parser.ast.PolyglotExpressionNode}s via a lazily initialized
 * {@link PolyglotBridge}.
 */
public final class PolyglotExecutor {

    private static volatile PolyglotBridge bridge;

    private PolyglotExecutor() {
    }

    /**
     * Returns the shared {@link PolyglotBridge}, lazily creating one if not yet configured.
     *
     * @return shared {@link PolyglotBridge}
     */
    public static PolyglotBridge getBridge() {
        PolyglotBridge current = bridge;
        if (current == null) {
            synchronized (PolyglotExecutor.class) {
                current = bridge;
                if (current == null) {
                    current = new PolyglotBridge();
                    bridge = current;
                }
            }
        }
        return current;
    }

    /**
     * Configures a custom {@link PolyglotBridge} for rule execution.
     *
     * @param customBridge bridge instance (may be {@code null} to reset)
     */
    public static void setBridge(PolyglotBridge customBridge) {
        synchronized (PolyglotExecutor.class) {
            bridge = customBridge;
        }
    }

    /**
     * Evaluates a guest-language expression using variables from {@link ExecutionContext}.
     *
     * @param language guest language id ({@code python}, {@code js}, {@code ruby})
     * @param source   guest source string
     * @param context  execution context providing host bindings
     * @return evaluated Java result
     */
    public static Object evaluate(String language, String source, ExecutionContext context) {
        Map<String, Object> bindings = context != null ? context.getVariables() : Collections.emptyMap();
        return getBridge().evaluate(language, source, bindings);
    }

    /**
     * Evaluates a guest-language expression and coerces numeric results to {@code double}.
     *
     * @param language guest language id
     * @param source   guest source string
     * @param context  execution context providing host bindings
     * @return numeric evaluation result as {@code double}
     */
    public static double evaluateDouble(ExecutionContext context, String language, String source) {
        Object result = evaluate(language, source, context);
        if (result instanceof Number n) {
            return n.doubleValue();
        }
        if (result instanceof Boolean b) {
            return b ? 1.0 : 0.0;
        }
        throw new IllegalStateException(
                "Expected numeric result from " + language + " polyglot expression, got: " + result);
    }

    /**
     * Evaluates a guest-language expression and coerces the result to {@code boolean}.
     *
     * @param context  execution context providing host bindings
     * @param language guest language id
     * @param source   guest source string
     * @return boolean evaluation result
     */
    public static boolean evaluateBoolean(ExecutionContext context, String language, String source) {
        Object result = evaluate(language, source, context);
        if (result instanceof Boolean b) {
            return b;
        }
        if (result instanceof Number n) {
            return n.doubleValue() != 0.0;
        }
        return result != null;
    }
}
