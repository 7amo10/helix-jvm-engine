package com.helix.core.parser.ast;

import com.helix.core.polyglot.PolyglotContextPool;

import java.util.Locale;
import java.util.Objects;

/**
 * AST node representing an embedded Truffle guest-language expression
 * ({@code PYTHON(...)}, {@code JS(...)}, or {@code RUBY(...)}).
 * <p>
 * Evaluates via {@link com.helix.core.polyglot.PolyglotBridge} at runtime and
 * defaults to {@code double} in static type inference so it can participate in
 * numeric and boolean guard expressions (e.g. {@code amount > 100 && PYTHON("amount * 0.1") > 10}).
 */
public class PolyglotExpressionNode implements ExpressionNode {

    private final String language;
    private final String source;

    /**
     * Constructs a {@link PolyglotExpressionNode}.
     *
     * @param language guest language identifier ({@code python}, {@code js}, {@code ruby})
     * @param source   raw guest-language source snippet
     */
    public PolyglotExpressionNode(String language, String source) {
        this.language = PolyglotContextPool.normalizeLanguage(language);
        if (source == null || source.isBlank()) {
            throw new IllegalArgumentException("Polyglot source cannot be null or blank");
        }
        this.source = source.trim();
    }

    /**
     * Returns the canonical Truffle guest language identifier ({@code python}, {@code js}, or {@code ruby}).
     *
     * @return canonical language id
     */
    public String getLanguage() {
        return language;
    }

    /**
     * Returns the raw guest-language source code.
     *
     * @return guest source string
     */
    public String getSource() {
        return source;
    }

    @Override
    public <R> R accept(AstVisitor<R> visitor) {
        return visitor.visit(this);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        PolyglotExpressionNode that = (PolyglotExpressionNode) o;
        return Objects.equals(language, that.language) && Objects.equals(source, that.source);
    }

    @Override
    public int hashCode() {
        return Objects.hash(language, source);
    }

    @Override
    public String toString() {
        return language.toUpperCase(Locale.ROOT) + "(\"" + source + "\")";
    }
}
