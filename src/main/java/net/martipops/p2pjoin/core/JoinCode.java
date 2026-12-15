package net.martipops.p2pjoin.core;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A join code is {@code <endpoint id>.<access token>}: the server's iroh public key (52 base32
 * characters) and a random access token (24 base32 characters). Players paste it as a server
 * address; it may end in ".p2p". Each part is a valid hostname label, so Minecraft accepts it.
 */
public final class JoinCode {
    private static final Pattern CODE = Pattern.compile("[a-z2-7]{52}\\.[a-z2-7]{24}");
    private static final String SUFFIX = ".p2p";
    /** Characters in a code: 52 for the id, a dot, 24 for the token. */
    public static final int LENGTH = 77;

    private JoinCode() {}

    /** The normalized code if {@code host} is one, else null. */
    public static String parse(String host) {
        if (host == null) {
            return null;
        }
        String h = host.trim().toLowerCase(Locale.ROOT);
        if (h.endsWith(SUFFIX)) {
            h = h.substring(0, h.length() - SUFFIX.length());
        }
        return CODE.matcher(h).matches() ? h : null;
    }

    /** Any code inside longer text, any case, for redaction. */
    private static final Pattern IN_TEXT = Pattern.compile("(?i)(?<![a-z2-7])([a-z2-7]{52})\\.[a-z2-7]{24}(?![a-z2-7])");

    /** The server's endpoint id: stable across token rotations. */
    public static String id(String code) {
        return code.substring(0, code.indexOf('.'));
    }

    /**
     * Every name a blocklist might know this server by, all checked before a helper starts: the
     * address as typed, the canonical code with and without ".p2p", and the stable endpoint id (with
     * and without ".p2p"), so a block on the server survives token rotation and spelling changes.
     */
    public static List<String> policyNames(String typed, String code) {
        LinkedHashSet<String> names = new LinkedHashSet<>();
        names.add(typed);
        names.add(code);
        names.add(code + SUFFIX);
        names.add(id(code) + SUFFIX);
        names.add(id(code));
        return List.copyOf(names);
    }

    /** {@code text} with every join code's token hidden; the id's first 8 characters stay, for tracing. */
    public static String redact(String text) {
        if (text == null || text.length() < LENGTH) {
            return text;
        }
        Matcher m = IN_TEXT.matcher(text);
        if (!m.find()) {
            return text;
        }
        StringBuilder out = new StringBuilder();
        do {
            m.appendReplacement(out, Matcher.quoteReplacement(m.group(1).substring(0, 8).toLowerCase(Locale.ROOT) + "….<token hidden>"));
        } while (m.find());
        m.appendTail(out);
        return out.toString();
    }

    public static boolean containsCode(String text) {
        return text != null && text.length() >= LENGTH && IN_TEXT.matcher(text).find();
    }

    /** Shorter than this, it's a typo or a word, not a cut-off code. */
    private static final int MIN_PARTIAL = 20;

    /** What the Join by code box holds. */
    public enum Check { EMPTY, OK, CUT_OFF, NOT_A_CODE }

    /** Only code characters (and an optional dot): a code that lost its start or end while being copied. */
    private static final Pattern PARTIAL = Pattern.compile("[a-z2-7]{" + MIN_PARTIAL + ",52}(\\.[a-z2-7]{0,24})?");

    /**
     * The code in pasted text, or null. Forgiving, because codes travel through chat apps: any case, a
     * ".p2p" end, spaces or line breaks inside it (a chat app wrapping it), or words around it
     * ("my code: …").
     */
    public static String findIn(String text) {
        if (text == null) {
            return null;
        }
        Matcher whole = IN_TEXT.matcher(text);
        if (whole.find()) {
            return parse(whole.group());
        }
        // Wrapped: rejoin runs of neighbouring words, so the words around the code stay apart from it.
        String[] words = text.trim().split("\\s+");
        for (int i = 0; i < words.length; i++) {
            StringBuilder joined = new StringBuilder();
            for (int j = i; j < words.length && joined.length() <= MAX_JOINED; j++) {
                joined.append(words[j]);
                Matcher m = IN_TEXT.matcher(joined);
                if (m.find()) {
                    return parse(m.group());
                }
            }
        }
        return null;
    }

    /** A code with its ".p2p" and some punctuation around it: past this, a run of words can't be one. */
    private static final int MAX_JOINED = LENGTH + 16;

    /** Whether {@code text} holds a code, and if not, whether it looks like part of one. */
    public static Check check(String text) {
        String t = text == null ? "" : squeeze(text).toLowerCase(Locale.ROOT);
        if (t.isEmpty()) {
            return Check.EMPTY;
        }
        if (findIn(text) != null) {
            return Check.OK;
        }
        if (t.endsWith(SUFFIX)) {
            t = t.substring(0, t.length() - SUFFIX.length());
        }
        return PARTIAL.matcher(t).matches() ? Check.CUT_OFF : Check.NOT_A_CODE;
    }

    private static String squeeze(String text) {
        return text.replaceAll("\\s+", "");
    }

    /** First 8 characters of the id, for logs (never the token). */
    public static String shortId(String code) {
        return code.substring(0, 8);
    }
}
