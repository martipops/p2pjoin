package net.martipops.p2pjoin.core;

import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import net.martipops.p2pjoin.Config;

/**
 * Fabric's config file, {@code config/p2pjoin-common.properties}: the same keys, defaults and comments
 * as NeoForge's p2pjoin-common.toml. Read once at start. A missing file is written with the defaults; a
 * missing key gets its default, a bad value its default and a warning, and the file is then rewritten
 * with every key (keeping the good values).
 *
 * <p>Fail safe: hosting is never switched on by a problem with the file. A file that can't be read or
 * parsed (a bad {@code \\u} escape, say) leaves hosting off ({@code host.enabled=false}) and the file
 * untouched; a bad {@code host.enabled} value reads as false. The values read are kept even if writing the
 * completed file fails. {@link #load} never throws.
 */
public final class PropertiesConfig implements Config.Source {
    private final Map<String, Object> values = new HashMap<>();
    private final List<String> warnings = new ArrayList<>();

    private PropertiesConfig() {}

    /** Load (and complete) the file. Never throws: see the class comment for what a bad file does. */
    public static PropertiesConfig load(Path file) {
        PropertiesConfig c = new PropertiesConfig();
        Properties p = new Properties();
        // Only a definite "no such file" is a first run. Any other lookup outcome (an unreadable parent, a
        // symlink, an unknown status) is read like an existing file, so a failure there keeps hosting off.
        boolean firstRun = Files.notExists(file, LinkOption.NOFOLLOW_LINKS);
        boolean complete = !firstRun;
        if (!firstRun) {
            try {
                p.load(new StringReader(Files.readString(file, StandardCharsets.UTF_8)));
            } catch (IOException | RuntimeException e) {
                // Unreadable, not UTF-8, or a malformed escape (IllegalArgumentException): don't guess.
                c.warnings.add("can't be read (" + e.getClass().getSimpleName() + ": " + e.getMessage()
                        + "); hosting stays off until it is fixed, and the file is left as it is");
                for (Config.Setting<?> s : Config.ALL) {
                    c.values.put(s.key, s == Config.HOST_ENABLED ? Boolean.FALSE : s.def);
                }
                return c;
            }
        }
        for (Config.Setting<?> s : Config.ALL) {
            String text = p.getProperty(s.key);
            Object v = text == null ? null : s.parse(text);
            if (text == null) {
                complete = false;
            } else if (v == null) {
                // A mistyped host.enabled must not switch hosting on.
                Object fallback = s == Config.HOST_ENABLED ? Boolean.FALSE : s.def;
                c.warnings.add(s.key + "=" + text + " is not a valid value; using " + fallback);
                v = fallback;
                complete = false;
            }
            c.values.put(s.key, v == null ? s.def : v);
        }
        if (!complete) {
            try {
                Files.createDirectories(file.toAbsolutePath().getParent());
                Files.writeString(file, c.render(), StandardCharsets.UTF_8);
            } catch (IOException | RuntimeException e) {
                c.warnings.add("could not be completed (" + e.getClass().getSimpleName() + ": " + e.getMessage()
                        + "); using the values read and the defaults for missing keys");
            }
        }
        return c;
    }

    /** What was wrong with the file (for the log); empty if nothing. */
    public List<String> warnings() {
        return List.copyOf(warnings);
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T get(Config.Setting<T> s) {
        return (T) values.getOrDefault(s.key, s.def);
    }

    String render() {
        StringBuilder b = new StringBuilder("# P2P Join settings (the same keys as NeoForge's p2pjoin-common.toml). Read at start.\n");
        for (Config.Setting<?> s : Config.ALL) {
            b.append('\n');
            for (String line : s.comment) {
                b.append("# ").append(line).append('\n');
            }
            if (s instanceof Config.Int i) {
                b.append("# Range: ").append(i.min).append(" ~ ").append(i.max).append('\n');
            }
            b.append(s.key).append('=').append(escape(String.valueOf(values.get(s.key)))).append('\n');
        }
        return b.toString();
    }

    /** A properties value: backslashes and a leading space escaped, nothing else needs it on one line. */
    private static String escape(String v) {
        String e = v.replace("\\", "\\\\").replace("\n", "\\n");
        return e.startsWith(" ") ? "\\" + e : e;
    }
}
