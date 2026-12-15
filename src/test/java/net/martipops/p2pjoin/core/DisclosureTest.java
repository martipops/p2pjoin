package net.martipops.p2pjoin.core;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

/** P2: the join code (a bearer token) stays out of logs and command output that gets logged. */
class DisclosureTest {
    static final String ID = "dmvbt6tqmvkyy7ypvzl5qbgk5zvmzcd7vd3zrgeo5fbuuxjmjfza";
    static final String TOKEN = "3roaasdrxgk6fmhzjemlvzmg";
    static final String CODE = ID + "." + TOKEN;

    @Test
    void redactHidesTheTokenInAnySpelling() {
        assertEquals("dmvbt6tq….<token hidden>", JoinCode.redact(CODE));
        String upper = "Connecting to " + CODE.toUpperCase() + ".p2p, 25565";
        String r = JoinCode.redact(upper);
        assertFalse(r.toLowerCase().contains(TOKEN), r);
        assertTrue(r.startsWith("Connecting to dmvbt6tq…"), r);
        assertEquals("no code here", JoinCode.redact("no code here"));
    }

    @Test
    void codeRepliesShowTheCodeOnlyWhereItIsNotLogged() {
        Path file = Path.of("p2pjoin", "join-code.txt");
        CodeReply.Reply player = CodeReply.forChannel(CodeReply.Channel.PLAYER, CODE, file);
        assertFalse(player.text().contains(TOKEN), "chat text gets logged by the client");
        assertEquals(CODE, player.copyValue(), "the code is behind click-to-copy");
        CodeReply.Reply console = CodeReply.forChannel(CodeReply.Channel.CONSOLE, CODE, file);
        assertFalse(console.text().contains(TOKEN), "console output is the server log");
        assertNull(console.copyValue());
        assertTrue(console.text().contains("join-code.txt"));
        assertTrue(CodeReply.forChannel(CodeReply.Channel.RCON, CODE, file).text().contains(CODE));
    }

    @Test
    void logSafeHidesTheTokenInWhateverIsLogged() {
        // ServerStatusPinger logs a ServerAddress object; its text holds the code.
        Object address = new Object() {
            @Override
            public String toString() {
                return "ServerAddress[host=" + CODE + ", port=25565]";
            }
        };
        String r = (String) LogSafe.text(address);
        assertFalse(r.contains(TOKEN), r);
        assertTrue(r.contains("dmvbt6tq….<token hidden>"), r);
        assertNull(LogSafe.text(null));
        assertEquals("no code", LogSafe.text("no code"));
        Object[] args = {"name", CODE, new RuntimeException("x")};
        Object[] safe = LogSafe.textAt(args, 1);
        assertEquals("dmvbt6tq….<token hidden>", safe[1]);
        assertSame(args[2], safe[2], "the exception stays for the stack trace");
        assertEquals(CODE, args[1], "the caller's array is untouched");
    }

    /** Guava's parse error for a code with a bad port repeats the whole input. */
    @Test
    void aParseErrorHoldingACodeIsRedactedAndKeepsItsStack() {
        IllegalArgumentException e = new IllegalArgumentException("Unparseable port number: " + CODE + ":99x");
        Object safe = LogSafe.throwable(e);
        assertNotSame(e, safe);
        Throwable t = (Throwable) safe;
        assertFalse(t.toString().contains(TOKEN), t.toString());
        assertTrue(t.getMessage().contains("dmvbt6tq….<token hidden>"), t.getMessage());
        assertArrayEquals(e.getStackTrace(), t.getStackTrace());
        Exception plain = new IllegalArgumentException("Unparseable port number: example.com:99x");
        assertSame(plain, LogSafe.throwable(plain), "no code: the original, cause and all");
        assertEquals("x", LogSafe.throwable("x"));
    }

    private static final Path MAIN = Path.of("src/main/java/net/martipops/p2pjoin");
    /** The shared code and both loaders' entry points. */
    private static final java.util.List<Path> ALL_SOURCES = java.util.List.of(MAIN,
            Path.of("src/neoforge/java"), Path.of("src/fabric/java"));

    private static java.util.List<Path> javaFiles() throws java.io.IOException {
        java.util.List<Path> out = new java.util.ArrayList<>();
        for (Path root : ALL_SOURCES) {
            try (var files = java.nio.file.Files.walk(root)) {
                files.filter(x -> x.toString().endsWith(".java")).forEach(out::add);
            }
        }
        return out;
    }

    /**
     * No global log filter any more (it deadlocked mod loading and a reload could drop it): the
     * code stays out of logs because nothing of ours logs it. Every log argument that is free text
     * from elsewhere (an error message, a reason, a helper's line, an exception) goes through
     * LogSafe, and a code is only ever logged as its short id.
     */
    @Test
    void ourLogCallsNeverCarryACodeOrUnredactedFreeText() throws Exception {
        java.util.regex.Pattern call = java.util.regex.Pattern.compile("LOG\\.(trace|debug|info|warn|error)\\((.*)");
        java.util.regex.Pattern freeText = java.util.regex.Pattern.compile(
                "(getMessage\\(\\)|\\.message\\(\\)|\\.why\\(\\)|\\.reason\\(\\)|line\\.text\\(\\)|\\btarget\\b|\\bwhy\\b|, e\\)|\\(w\\)|, w\\)|, b\\))");
        java.util.List<String> bad = new java.util.ArrayList<>();
        int calls = 0;
        {
            for (Path f : javaFiles()) {
                java.util.List<String> lines = java.nio.file.Files.readAllLines(f);
                for (int i = 0; i < lines.size(); i++) {
                    var m = call.matcher(lines.get(i));
                    if (!m.find()) {
                        continue;
                    }
                    calls++;
                    String args = m.group(2);
                    String stripped = args.replaceAll("LogSafe\\.text\\((?:[^()]|\\([^()]*\\))*\\)", "SAFE")
                            .replaceAll("Integer\\.valueOf\\([^)]*\\)", "SAFE")
                            .replaceAll("JoinCode\\.shortId\\([^)]*\\)\\)?", "SAFE")
                            .replaceAll("\"(?:[^\"\\\\]|\\\\.)*\"", "\"\"");
                    if (freeText.matcher(stripped).find() || stripped.matches(".*\\b(code|c|r\\.code\\(\\))\\b.*")) {
                        bad.add(f.getFileName() + ":" + (i + 1) + ": " + lines.get(i).trim());
                    }
                }
            }
        }
        assertTrue(calls > 30, "found the log calls (" + calls + ")");
        assertEquals(java.util.List.of(), bad);
    }

    @Test
    void noGlobalLogFilterIsInstalled() throws Exception {
        {
            for (Path f : javaFiles()) {
                String src = java.nio.file.Files.readString(f);
                assertFalse(src.contains("org.apache.logging.log4j"), f + " touches log4j");
            }
        }
    }

    /** The vanilla client lines that log the server address are wired through LogSafe. */
    @Test
    void vanillaAddressLinesAreRedactedByMixins() throws Exception {
        String json = java.nio.file.Files.readString(Path.of("src/main/resources/p2pjoin.mixins.json"));
        for (String m : java.util.List.of("ConnectScreenLogMixin", "ConnectThreadLogMixin",
                "ServerStatusPingerLogMixin", "ServerEntryLogMixin", "ServerAddressLogMixin")) {
            assertTrue(json.contains("\"" + m + "\""), m);
            String src = java.nio.file.Files.readString(MAIN.resolve("mixin/" + m + ".java"));
            assertTrue(src.contains("LogSafe.text"), m);
        }
    }
}
