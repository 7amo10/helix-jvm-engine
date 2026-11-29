package com.helix.maven;

import com.helix.api.CompiledRule;
import com.helix.api.ExecutionContext;
import com.helix.core.RuleCompiler;
import com.helix.core.batch.BatchDispatcher;
import com.helix.core.executor.SyncExecutor;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Representative rule compilation and evaluation harness executed by {@link NativeHintsMojo}
 * under the GraalVM native-image tracing agent ({@code -agentlib:native-image-agent}) to capture
 * dynamic reflection, resource, proxy, JNI, and serialization metadata.
 */
public final class NativeHintsProbeRunner {

    private NativeHintsProbeRunner() {
    }

    public static void main(String[] args) throws Exception {
        List<String> expressions = new ArrayList<>();
        if (args != null && args.length > 0) {
            for (String arg : args) {
                if (arg != null && !arg.isBlank()) {
                    expressions.add(arg);
                }
            }
        }
        if (expressions.isEmpty()) {
            expressions.add("amount > 1000.0 && riskScore < 0.5");
            expressions.add("(velocity * 2.0 + weight) >= 500.0");
        }

        executeProbe(expressions);
    }

    /**
     * Compiles and evaluates the provided rule expressions via {@link RuleCompiler},
     * {@link SyncExecutor}, and {@link BatchDispatcher}.
     *
     * @param expressions list of rule expressions to exercise
     * @throws Exception if compilation or execution fails
     */
    public static void executeProbe(List<String> expressions) throws Exception {
        RuleCompiler compiler = new RuleCompiler();
        SyncExecutor syncExecutor = new SyncExecutor();
        BatchDispatcher batchDispatcher = new BatchDispatcher();

        List<ExecutionContext> batch = new ArrayList<>();
        for (int i = 0; i < 16; i++) {
            batch.add(new ExecutionContext(Map.of(
                    "amount", 500.0 + i * 100.0,
                    "riskScore", 0.25,
                    "velocity", 200.0 + i * 10.0,
                    "weight", 150.0
            )));
        }

        int index = 0;
        for (String expr : expressions) {
            String ruleJson = String.format("""
                    {
                        "name": "NativeHintsProbeRule_%d",
                        "version": "1.0.0",
                        "expression": "%s",
                        "inputSchema": {
                            "amount": "double",
                            "riskScore": "double",
                            "velocity": "double",
                            "weight": "double"
                        }
                    }
                    """, index++, expr.replace("\"", "\\\""));

            CompiledRule compiled = compiler.compile(ruleJson);
            syncExecutor.execute(compiled, batch.get(0));
            batchDispatcher.dispatch(expr, batch);
        }
    }
}
