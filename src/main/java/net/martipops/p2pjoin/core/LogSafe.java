package net.martipops.p2pjoin.core;

/**
 * Redaction at the call site: our own log lines, and the few vanilla client lines that log the
 * server address (which is the join code when joining by code), pass their argument through here.
 * There is no global log filter: it ran inside every thread's log call, where it deadlocked mod
 * loading, and a configuration reload could drop it.
 */
public final class LogSafe {
    private LogSafe() {}

    /** {@code value} as text, with any join code's token hidden; null stays null. */
    public static Object text(Object value) {
        return value == null ? null : JoinCode.redact(String.valueOf(value));
    }

    /** A copy of {@code args} with element {@code index} passed through {@link #text}. */
    public static Object[] textAt(Object[] args, int index) {
        if (args == null || index >= args.length) {
            return args;
        }
        Object[] out = args.clone();
        out[index] = text(out[index]);
        return out;
    }

    /**
     * {@code value} if it is not an exception whose message holds a code; otherwise a copy of the
     * same type's message, redacted, with the same stack (the stack holds no code). Causes are
     * dropped from the copy.
     */
    public static Object throwable(Object value) {
        if (!(value instanceof Throwable t) || t.getMessage() == null || !JoinCode.containsCode(t.getMessage())) {
            return value;
        }
        IllegalArgumentException copy = new IllegalArgumentException(
                t.getClass().getName() + ": " + JoinCode.redact(t.getMessage()));
        copy.setStackTrace(t.getStackTrace());
        return copy;
    }
}
