package com.helix.core.nativeimage;

import com.helix.api.CompiledRule;
import com.helix.api.ExecutionContext;
import com.helix.api.ExecutionResult;
import com.helix.api.Rule;
import com.helix.core.RuleCompiler;
import com.helix.core.bytecode.ByteBuddyGenerator;
import com.helix.core.parser.RuleParser;
import com.helix.core.parser.ast.AstBuilder;
import com.helix.core.parser.ast.ExpressionNode;
import org.graalvm.nativeimage.hosted.Feature;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class SubstrateBytecodeExecutorTest {

    @AfterEach
    void clearProfileProperty() {
        System.clearProperty(RuleCompiler.EXECUTION_PROFILE_PROPERTY);
    }

    @Test
    @DisplayName("SubstrateBytecodeExecutor produces evaluation results identical to ByteBuddyGenerator across all operator types")
    void testEvaluationEquivalenceAcrossOperators() throws Exception {
        RuleParser parser = new RuleParser();
        AstBuilder astBuilder = new AstBuilder();
        SubstrateBytecodeExecutor substrateExecutor = new SubstrateBytecodeExecutor();
        ByteBuddyGenerator jvmGenerator = new ByteBuddyGenerator();

        record Case(String json, Map<String, Object> vars) {}
        List<Case> cases = List.of(
                new Case("""
                        {"name":"NumericCmp","expression":"(amount > 1000.0 && riskScore <= 0.5) || vip == true",
                         "inputSchema":{"amount":"double","riskScore":"double","vip":"boolean"}}""",
                        Map.of("amount", 1500.0, "riskScore", 0.3, "vip", false)),
                new Case("""
                        {"name":"NumericFalse","expression":"amount >= 2000.0 && riskScore < 0.2",
                         "inputSchema":{"amount":"double","riskScore":"double"}}""",
                        Map.of("amount", 1500.0, "riskScore", 0.3)),
                new Case("""
                        {"name":"Arithmetic","expression":"(price * quantity) + tax - discount",
                         "inputSchema":{"price":"double","quantity":"double","tax":"double","discount":"double"}}""",
                        Map.of("price", 25.0, "quantity", 4.0, "tax", 8.5, "discount", 3.5)),
                new Case("""
                        {"name":"StringCmp","expression":"country == \\"US\\" && !(tier == \\"BLOCKED\\")",
                         "inputSchema":{"country":"string","tier":"string"}}""",
                        Map.of("country", "US", "tier", "GOLD"))
        );

        for (Case tc : cases) {
            Rule rule = parser.parse(tc.json());
            ExpressionNode ast = astBuilder.buildAst(rule.getExpression());

            CompiledRule substrateRule = substrateExecutor.generate(rule, ast);
            CompiledRule jvmRule = jvmGenerator.generate(rule, ast);

            ExecutionContext ctx = new ExecutionContext(tc.vars());
            ExecutionResult substrateResult = substrateRule.execute(ctx);
            ExecutionResult jvmResult = jvmRule.execute(ctx);

            assertEquals(jvmResult.isSuccess(), substrateResult.isSuccess(),
                    "Success state mismatch for rule " + rule.getName());
            assertEquals(jvmResult.getResult().orElse(null), substrateResult.getResult().orElse(null),
                    "Result value mismatch for rule " + rule.getName());
        }
    }

    @Test
    @DisplayName("RuleCompiler selects SubstrateBytecodeExecutor when helix.execution.profile=native is set")
    void testRuleCompilerSelectsSubstrateInNativeProfile() throws Exception {
        System.setProperty(RuleCompiler.EXECUTION_PROFILE_PROPERTY, RuleCompiler.NATIVE_PROFILE);

        RuleCompiler nativeCompiler = new RuleCompiler();
        assertTrue(RuleCompiler.isNativeProfileActive());
        assertEquals(RuleCompiler.GeneratorType.SUBSTRATE, nativeCompiler.getDefaultGeneratorType());

        String json = """
                {
                    "name": "NativeProfileRule",
                    "expression": "amount > 100.0 && active == true",
                    "inputSchema": {
                        "amount": "double",
                        "active": "boolean"
                    }
                }
                """;

        CompiledRule compiled = nativeCompiler.compile(json);
        assertTrue(compiled.getClass().getName().contains("SubstrateCompiledRule"),
                "Expected SubstrateCompiledRule when native profile is active, got: " + compiled.getClass().getName());

        ExecutionResult res = compiled.execute(new ExecutionContext(Map.of("amount", 250.0, "active", true)));
        assertTrue(res.isSuccess());
        assertEquals(Boolean.TRUE, res.getResult().orElse(null));
    }

    @Test
    @DisplayName("NativeImageFeature implements GraalVM Feature interface and exposes substitution targets")
    void testNativeImageFeatureContract() {
        NativeImageFeature feature = new NativeImageFeature();
        assertInstanceOf(Feature.class, feature);
        assertEquals("HelixNativeImageFeature", feature.getDescription());
        assertFalse(NativeImageFeature.getEngineReflectionTargets().isEmpty());
    }
}
