package net.martipops.p2pjoin.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class CommandHelpTest {
    private static final Path HOST_TUNNEL =
            Path.of("src/main/java/net/martipops/p2pjoin/server/HostTunnel.java");

    @Test
    void usageListsEverySubcommandOnOneLineWithWhatAndWho() {
        List<String> lines = CommandHelp.lines();
        assertEquals(1 + CommandHelp.ENTRIES.size(), lines.size(), "a header, then one line per subcommand");
        for (int i = 0; i < CommandHelp.ENTRIES.size(); i++) {
            CommandHelp.Entry e = CommandHelp.ENTRIES.get(i);
            String line = lines.get(i + 1);
            assertTrue(line.startsWith("  /p2pjoin " + e.name() + " - "), line);
            assertTrue(line.contains(e.what()), line);
            assertTrue(line.endsWith("[" + e.who().text + "]"), line);
        }
        for (String name : List.of("help", "status", "code", "rotate", "stop")) {
            assertTrue(CommandHelp.text().contains("/p2pjoin " + name + " "), name);
        }
    }

    @Test
    void everyHostCommandSaysWhoRunsItOnAServerAndInSingleplayer() {
        for (CommandHelp.Entry e : CommandHelp.ENTRIES) {
            if (e.who() != CommandHelp.Who.ANYONE) {
                assertTrue(e.who().text.contains("world host"), e.name());
            }
        }
    }

    @Test
    void helpIsShortEnoughForChat() {
        for (String line : CommandHelp.lines()) {
            assertTrue(line.length() <= 80, "one chat line: " + line);
        }
    }

    @Test
    void usageCarriesNothingSecret() {
        String t = CommandHelp.text();
        assertTrue(!t.matches("(?s).*[a-z2-7]{52}\\.[a-z2-7]{24}.*"), "no join code in the usage");
    }

    /**
     * The help must describe the command tree HostTunnel registers: the same subcommands, and for each
     * the permission level it really requires (none for help).
     */
    @Test
    void helpMatchesTheRegisteredSubcommandsAndTheirPermissions() throws Exception {
        String src = Files.readString(HOST_TUNNEL);
        assertTrue(src.contains("Commands.literal(CommandHelp.ROOT)\n                .executes(HostTunnel::help)"),
                "a bare /p2pjoin prints the usage");
        // HostTunnel's own level constants (vanilla's Commands.LEVEL_* are gone in 26.4), each the vanilla permission.
        for (String[] level : new String[][] {{"GAMEMASTERS", "GAMEMASTER"}, {"ADMINS", "ADMIN"}, {"OWNERS", "OWNER"}}) {
            assertTrue(src.contains("PermissionCheck " + level[0] + " = new PermissionCheck.Require(Permissions.COMMANDS_"
                    + level[1] + ");"), level[0]);
        }
        // Each host subcommand checks who runs it when it runs (26.4 can't carry our check as a requirement).
        assertTrue(src.contains("return b.executes(ctx -> {\n            if (!who.test(ctx.getSource())) {"));
        Map<String, CommandHelp.Who> registered = new LinkedHashMap<>();
        Matcher m = Pattern.compile(
                        "(?:Commands\\.literal|sub)\\(CommandHelp\\.([A-Z]+)"
                                + "(?:, (?:host\\(([A-Z]+)\\)|(HostTunnel::isWorldHost)), ctx ->)?")
                .matcher(src);
        while (m.find()) {
            if (m.group(1).equals("ROOT")) {
                continue;
            }
            String name = (String) CommandHelp.class.getField(m.group(1)).get(null);
            CommandHelp.Who who = m.group(3) != null ? CommandHelp.Who.WORLD_HOST
                    : m.group(2) == null ? CommandHelp.Who.ANYONE : switch (m.group(2)) {
                case "GAMEMASTERS" -> CommandHelp.Who.OP2;
                case "ADMINS" -> CommandHelp.Who.OP3;
                case "OWNERS" -> CommandHelp.Who.OP4;
                default -> throw new AssertionError("unknown level " + m.group(2));
            };
            registered.put(name, who);
        }
        Map<String, CommandHelp.Who> documented = new LinkedHashMap<>();
        CommandHelp.ENTRIES.forEach(e -> documented.put(e.name(), e.who()));
        assertEquals(documented, registered);
        assertTrue(!Pattern.compile("Commands\\.literal\\(\"").matcher(src).find(),
                "every subcommand name comes from CommandHelp, so none can be left out of the help");
    }
}
