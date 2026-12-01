package com.helix.core.parser.ast;

import com.helix.api.CompiledRule;
import com.helix.api.ExecutionContext;
import com.helix.api.ExecutionResult;
import com.helix.api.Rule;
import com.helix.core.RuleCompiler;
import com.helix.core.batch.VectorizabilityClassifier;
import com.helix.core.parser.ExpressionRuleParser;
import com.helix.core.parser.TypeChecker;
import com.helix.core.parser.TypeContext;
import com.helix.core.parser.TypeMismatchException;
import com.helix.core.polyglot.PolyglotSandboxViolationException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class PolyglotExpressionNodeTest {

    @Test
    @DisplayName("AstBuilder and ExpressionRuleParser parse PYTHON, JS, and RUBY expressions")
    void testParsesPythonJsAndRubyExpressions() throws Exception {
        AstBuilder astBuilder = new AstBuilder();
        ExpressionRuleParser exprParser = new ExpressionRuleParser();

        ExpressionNode pyNode = astBuilder.buildAst("PYTHON(\"amount * 0.15\")");
        assertInstanceOf(PolyglotExpressionNode.class, pyNode);
        PolyglotExpressionNode py = (PolyglotExpressionNode) pyNode;
        assertEquals("python", py.getLanguage());
        assertEquals("amount * 0.15", py.getSource());

        ExpressionNode jsNode = exprParser.parse("JS(\"x + y * 2\")");
        assertInstanceOf(PolyglotExpressionNode.class, jsNode);
        PolyglotExpressionNode js = (PolyglotExpressionNode) jsNode;
        assertEquals("js", js.getLanguage());
        assertEquals("x + y * 2", js.getSource());

        ExpressionNode rubyNode = astBuilder.buildAst("RUBY(\"amount * 2\")");
        assertInstanceOf(PolyglotExpressionNode.class, rubyNode);
        PolyglotExpressionNode ruby = (PolyglotExpressionNode) rubyNode;
        assertEquals("ruby", ruby.getLanguage());
        assertEquals("amount * 2", ruby.getSource());

        // Balanced unquoted guest script
        ExpressionNode rawPy = astBuilder.buildAst("PYTHON(sum([1, 2, 3]))");
        assertInstanceOf(PolyglotExpressionNode.class, rawPy);
        assertEquals("sum([1, 2, 3])", ((PolyglotExpressionNode) rawPy).getSource());
    }

    @Test
    @DisplayName("Parses composite guard expression containing PolyglotExpressionNode")
    void testCompositeAstStructure() throws Exception {
        AstBuilder astBuilder = new AstBuilder();
        ExpressionNode root = astBuilder.buildAst("amount > 100 && PYTHON(\"amount * 0.2\") > 50.0");

        assertInstanceOf(BinaryOpNode.class, root);
        BinaryOpNode andNode = (BinaryOpNode) root;
        assertEquals(BinaryOpNode.Operator.AND, andNode.getOperator());

        assertInstanceOf(BinaryOpNode.class, andNode.getRight());
        BinaryOpNode cmp = (BinaryOpNode) andNode.getRight();
        assertInstanceOf(PolyglotExpressionNode.class, cmp.getLeft());
        assertEquals("python", ((PolyglotExpressionNode) cmp.getLeft()).getLanguage());
    }

    @Test
    @DisplayName("TypeChecker infers Double.class and enforces compatibility in boolean expressions")
    void testTypeCheckerInfersDoubleAndEnforcesCompatibility() throws Exception {
        AstBuilder astBuilder = new AstBuilder();
        TypeChecker checker = new TypeChecker(new TypeContext(Map.of("amount", Double.class)));

        ExpressionNode valid = astBuilder.buildAst("amount > 100 && PYTHON(\"amount * 0.15\") > 10.0");
        assertEquals(Boolean.class, checker.check(valid));

        ExpressionNode invalidBool = astBuilder.buildAst("!PYTHON(\"amount * 0.15\")");
        assertThrows(TypeMismatchException.class, () -> checker.check(invalidBool));
    }

    @Test
    @DisplayName("End-to-end compilation and evaluation via PolyglotBridge (BYTE_BUDDY & ASM)")
    void testEndToEndRuleCompilationAndEvaluation() throws Exception {
        RuleCompiler compiler = new RuleCompiler();
        Rule rule = new TestRule(
                "PolyglotFraudRule",
                "amount > 1000 && PYTHON(\"amount * 0.001\") > 0.7 && JS(\"active ? 1 : 0\") == 1",
                Map.of("amount", Double.class, "active", Boolean.class)
        );

        for (RuleCompiler.GeneratorType gen : new RuleCompiler.GeneratorType[]{
                RuleCompiler.GeneratorType.BYTE_BUDDY,
                RuleCompiler.GeneratorType.ASM
        }) {
            CompiledRule compiled = compiler.compile(rule, gen);
            assertEquals("python,js", compiled.getMetadata().get("polyglot-extension"));
            assertEquals("false", compiled.getMetadata().get("vectorizable"));

            ExecutionContext passCtx = new ExecutionContext(Map.of("amount", 1500.0, "active", true));
            ExecutionResult passRes = compiled.execute(passCtx);
            assertTrue(passRes.isSuccess());
            assertEquals(Boolean.TRUE, passRes.getResult().orElseThrow());

            ExecutionContext failCtx = new ExecutionContext(Map.of("amount", 1500.0, "active", false));
            ExecutionResult failRes = compiled.execute(failCtx);
            assertTrue(failRes.isSuccess());
            assertEquals(Boolean.FALSE, failRes.getResult().orElseThrow());
        }
    }

    @Test
    @DisplayName("VectorizabilityClassifier routes rules containing PolyglotExpressionNode to scalar execution")
    void testScalarRoutingClassification() throws Exception {
        VectorizabilityClassifier classifier = new VectorizabilityClassifier();
        AstBuilder astBuilder = new AstBuilder();

        ExpressionNode polyAst = astBuilder.buildAst("amount > 100 && JS(\"amount * 0.1\") > 5.0");
        assertFalse(classifier.classify(polyAst, Map.of("amount", Double.class)));

        RuleCompiler compiler = new RuleCompiler();
        Rule rule = new TestRule(
                "PolyglotScalarRule",
                "PYTHON(\"amount * 2\") > 100.0",
                Map.of("amount", Double.class)
        );
        CompiledRule compiled = compiler.compile(rule);
        assertFalse(classifier.classify(compiled));
    }

    @Test
    @DisplayName("Compiled polyglot rule enforces sandbox security via PolyglotBridge")
    void testCompiledRuleEnforcesSandboxSecurity() throws Exception {
        RuleCompiler compiler = new RuleCompiler();
        Rule maliciousRule = new TestRule(
                "MaliciousPolyglotRule",
                "PYTHON(\"import os; os.listdir('/')\") > 0",
                Map.of()
        );
        CompiledRule compiled = compiler.compile(maliciousRule);

        ExecutionResult res = compiled.execute(new ExecutionContext());
        assertFalse(res.isSuccess(), "Malicious polyglot rule must fail execution");
        Throwable error = res.getError().orElseThrow();
        boolean hasViolation = error instanceof PolyglotSandboxViolationException
                || error.getCause() instanceof PolyglotSandboxViolationException;
        assertTrue(hasViolation, "Expected PolyglotSandboxViolationException, got: " + error);
    }

    private record TestRule(String name, String expression, Map<String, Class<?>> inputSchema) implements Rule {
        @Override
        public String getName() {
            return name;
        }

        @Override
        public String getVersion() {
            return "1.0.0";
        }

        @Override
        public String getDescription() {
            return "Test rule";
        }

        @Override
        public String getExpression() {
            return expression;
        }

        @Override
        public Map<String, Class<?>> getInputSchema() {
            return inputSchema;
        }
    }
}
