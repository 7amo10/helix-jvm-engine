package com.helix.core.polyglot;

/**
 * Thrown when a Truffle polyglot guest script attempts a prohibited operation
 * (filesystem I/O, network access, native calls, host reflection, process creation,
 * or CPU/statement resource limit exhaustion) inside the Helix sandbox.
 */
public class PolyglotSandboxViolationException extends RuntimeException {

    private final String language;
    private final String violationCategory;

    /**
     * Constructs a violation exception with a descriptive message.
     *
     * @param message detail message
     */
    public PolyglotSandboxViolationException(String message) {
        this("unknown", "SANDBOX_VIOLATION", message, null);
    }

    /**
     * Constructs a violation exception with a message and underlying cause.
     *
     * @param message detail message
     * @param cause   underlying cause
     */
    public PolyglotSandboxViolationException(String message, Throwable cause) {
        this("unknown", "SANDBOX_VIOLATION", message, cause);
    }

    /**
     * Constructs a violation exception with language and category metadata.
     *
     * @param language          guest language identifier (e.g. {@code python}, {@code js})
     * @param violationCategory violation category (e.g. {@code FILESYSTEM_IO}, {@code RESOURCE_LIMIT})
     * @param message           detail message
     */
    public PolyglotSandboxViolationException(String language, String violationCategory, String message) {
        this(language, violationCategory, message, null);
    }

    /**
     * Constructs a violation exception with language, category, message, and cause.
     *
     * @param language          guest language identifier
     * @param violationCategory violation category
     * @param message           detail message
     * @param cause             underlying cause
     */
    public PolyglotSandboxViolationException(
            String language,
            String violationCategory,
            String message,
            Throwable cause) {
        super(message, cause);
        this.language = language;
        this.violationCategory = violationCategory;
    }

    /**
     * Returns the guest language where the violation occurred.
     *
     * @return guest language id
     */
    public String getLanguage() {
        return language;
    }

    /**
     * Returns the sandbox violation category.
     *
     * @return violation category
     */
    public String getViolationCategory() {
        return violationCategory;
    }
}
