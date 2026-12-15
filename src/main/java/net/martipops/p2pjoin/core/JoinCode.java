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

    /** First 8 characters of the id, for logs (never the token). */
    public static String shortId(String code) {
        return code.substring(0, 8);
    }
}
