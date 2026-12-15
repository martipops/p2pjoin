package net.martipops.p2pjoin.server;

import net.martipops.p2pjoin.core.LogSafe;
import com.mojang.brigadier.CommandDispatcher;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import net.martipops.p2pjoin.Config;
import net.martipops.p2pjoin.P2PJoin;
import net.martipops.p2pjoin.Platform;
import net.martipops.p2pjoin.core.CodeReply;
import net.martipops.p2pjoin.core.CommandHelp;
import net.martipops.p2pjoin.core.Helper;
import net.martipops.p2pjoin.core.HelperEvent;
import net.martipops.p2pjoin.core.HostPeers;
import net.martipops.p2pjoin.core.HostPolicy;
import net.martipops.p2pjoin.core.JoinCode;
import net.martipops.p2pjoin.core.NativeStore;
import net.martipops.p2pjoin.core.PrivateDir;
import net.martipops.p2pjoin.core.TargetAddress;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.rcon.RconConsoleSource;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.PermissionCheck;
import net.minecraft.server.permissions.Permissions;

/**
 * Host side: runs {@code p2pjoin-helper serve} pointed at this server's own listener, and nothing
 * else. Two modes:
 * <ul>
 *   <li><b>Dedicated server</b>: starts with the server. Stored key and token (a stable code), the
 *       code in {@code p2pjoin/join-code.txt}, and online-mode plus an enforced whitelist required.</li>
 *   <li><b>Singleplayer world</b> ({@link #openWorld}, from the pause screen): {@code --ephemeral},
 *       so a new code each time and no secret files (which is also what makes Windows hosts
 *       possible). The code goes only to the host's chat. There is no whitelist, so the code is the
 *       only gate; online-mode is still required. It stops with the world.</li>
 * </ul>
 * Rate limits, admission and log redaction are the same in both: same helper, same filter.
 * The loaders' entry points call {@link #onStarted}, {@link #onStopping}, {@link #onStopped} and
 * {@link #registerCommands} from their own server events.
 *
 * <p>Dedicated server details: the join code admits people who have it to the Minecraft port only; online-mode
 * and the whitelist decide who plays, so the tunnel refuses to start without them (see
 * {@link HostPolicy}).
 *
 * <p>State is owned here: STOPPED → STARTING → READY, and back to STOPPED on a requested stop or
 * FAILED if the helper dies or isn't ready within {@link #READY_DEADLINE_SECONDS}. The code is only
 * shown while READY, and never in the server log: it goes to {@code p2pjoin/join-code.txt} (0600)
 * and to {@code /p2pjoin code} (see {@link CodeReply}). A code file from an earlier run is removed
 * before anything else, so a stale one can't outlive a crash.
 */
public final class HostTunnel {
    private static final String KEY_FILE = "server.key";
    private static final String TOKEN_FILE = "access.token";
    private static final String CODE_FILE = "join-code.txt";
    /** A helper that hasn't reported ready by then is stopped and the tunnel marked FAILED. */
    static final long READY_DEADLINE_SECONDS = 60;
    private static final ScheduledExecutorService TIMER = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "p2pjoin-host-timer");
        t.setDaemon(true);
        return t;
    });

    public enum State { STOPPED, STARTING, READY, FAILED }

    /** Vanilla's command levels (Commands.LEVEL_*, gone in 26.4), built the same way on every version. */
    private static final PermissionCheck GAMEMASTERS = new PermissionCheck.Require(Permissions.COMMANDS_GAMEMASTER);
    private static final PermissionCheck ADMINS = new PermissionCheck.Require(Permissions.COMMANDS_ADMIN);
    private static final PermissionCheck OWNERS = new PermissionCheck.Require(Permissions.COMMANDS_OWNER);

    private static final NativeStore STORE = NativeStore.forThisJar();
    private static Helper helper;
    private static MinecraftServer server;
    /** True while {@link #server} is a singleplayer world opened to P2P (not a dedicated server). */
    private static boolean world;
    /**
     * Dev runs only (set by build.gradle, ignored in production): the dev clients have offline
     * accounts, so a world they host is switched to offline mode to let a second dev client in.
     * The policy then still refuses unless host.allowOpenServer=true.
     */
    private static final boolean DEV_OFFLINE_WORLD = Boolean.getBoolean("p2pjoin.dev.offlineWorld");
    private static volatile State state = State.STOPPED;
    private static volatile String code;
    private static volatile int codeRevision;
    /** The dedicated server's p2pjoin/ folder while its helper runs (null for a world). */
    private static Path codeDir;
    private static volatile String detail = "";
    /** Bumped for each helper started; callbacks from an older helper (e.g. after rotate) are ignored. */
    private static int generation;

    private HostTunnel() {}

    /** How the singleplayer host hears news: the client shows a toast. Called off the render thread. */
    public interface Notifier {
        void notify(String title, String body);
    }

    private static volatile Notifier notifier;
    /** Who came in by code, for the host's P2P screen and the console line. */
    private static final HostPeers PEERS = new HostPeers();

    /** The client registers its toasts here; without one (a dedicated server) the host gets chat. */
    public static void setNotifier(Notifier n) {
        notifier = n;
    }

    /** Players who came in by code, in arrival order. */
    public static List<HostPeers.Peer> players() {
        return PEERS.players();
    }

    private static String stateText() {
        return switch (state) {
            case READY -> "ready";
            case STARTING -> "starting";
            case STOPPED -> "off";
            case FAILED -> "failed";
        };
    }

    /** The one-line status: the console's, /p2pjoin status's, and the P2P screen's. */
    public static String statusLine() {
        String line = HostPeers.consoleLine(stateText(), PEERS.players());
        return state == State.READY || detail.isBlank() ? line : line + " (" + detail + ")";
    }

    /**
     * A player logged in (from a mixin on PlayerList.placeNewPlayer). If they came through this tunnel,
     * the host hears who, and how; a dedicated server's console gets the status line.
     */
    public static void playerJoined(MinecraftServer s, java.net.SocketAddress from, String name) {
        // Matched on the exact endpoint the helper connected from (loopback, or the server-ip it targets).
        if (s != server || !(from instanceof java.net.InetSocketAddress a) || a.isUnresolved() || a.getAddress() == null
                || !PEERS.playerJoined(HostPeers.endpoint(a.getAddress().getHostAddress(), a.getPort()), name)) {
            return;
        }
        String how = PEERS.players().stream().filter(p -> name.equals(p.player())).findFirst()
                .map(HostPeers.Peer::pathText).orElse("");
        if (world) {
            notifyHost(name + " joined by code", how);
        } else {
            P2PJoin.LOG.info("{}", statusLine());
        }
    }

    /** A player left (PlayerList.remove). */
    public static void playerLeft(MinecraftServer s, String name) {
        if (s == server && PEERS.playerLeft(name)) {
            playersChanged();
        }
    }

    /** Someone stopped playing by code: a dedicated server's console gets the new count, once. */
    private static void playersChanged() {
        if (!world) {
            P2PJoin.LOG.info("{}", statusLine());
        }
    }

    /** The server has started (dedicated or integrated). */
    public static void onStarted(MinecraftServer s) {
        if (!s.isDedicatedServer() || !Config.HOST_ENABLED.get()) {
            return;
        }
        server = s;
        world = false;
        start();
    }

    /**
     * Singleplayer: open this world, already published on {@code server.getPort()}, to P2P. Does
     * nothing if it is already open or opening.
     */
    public static synchronized void openWorld(MinecraftServer s) {
        if (s.isDedicatedServer() || (server == s && helper != null)) {
            return;
        }
        server = s;
        world = true;
        start();
    }

    /** For the pause screen: is this world open (or opening) to P2P. */
    public static synchronized boolean isOpenWorld(MinecraftServer s) {
        return world && server == s && helper != null;
    }

    /**
     * The host's Close to P2P button: like /p2pjoin stop. The helper's exit is waited for off the render
     * thread; the old code stops working at once.
     */
    public static void closeWorld(MinecraftServer s) {
        if (s == null || !isOpenWorld(s)) {
            return;
        }
        Thread.ofVirtual().name("p2pjoin-close").start(() -> {
            stop();
            notifyHost("Closed to P2P", "The old code no longer works.");
        });
    }

    public static State state() {
        return state;
    }

    public static String detail() {
        return detail;
    }

    /** The current code while READY, else null. Only for the host's own clipboard. */
    public static String code() {
        return code;
    }

    /** Bumped whenever the code is set or withdrawn, so a screen showing one can tell it changed. */
    public static int codeRevision() {
        return codeRevision;
    }

    private static synchronized void start() {
        // Dedicated: validate the folder first (ours, private, safe ancestry), then remove a code
        // file left by an earlier run through that validated path. A world keeps no files.
        Path dir = null;
        if (!world) {
            try {
                dir = PrivateDir.ensure(P2PJoin.workDir(), true);
            } catch (IOException e) {
                failStart(e.getMessage());
                return;
            }
            deleteCodeFile(dir);
            if (NativeStore.platform().startsWith("windows-")) {
                P2PJoin.LOG.error("P2P tunnel not started: hosting a dedicated server from Windows is not supported (run it on Linux or macOS, or open a singleplayer world to P2P)");
                setState(State.FAILED, "hosting a dedicated server from Windows is not supported");
                return;
            }
        } else if (DEV_OFFLINE_WORLD && !Platform.get().isProduction()) {
            server.setUsesAuthentication(false);
        }
        HostPolicy.Verdict verdict = world
                ? HostPolicy.checkWorld(server.usesAuthentication(), Config.ALLOW_OPEN_SERVER.get())
                : HostPolicy.check(server.usesAuthentication(), server.isUsingWhitelist(),
                        server.isEnforceWhitelist(), server.getPreventProxyConnections(), Config.ALLOW_OPEN_SERVER.get());
        verdict.warnings().forEach(w -> P2PJoin.LOG.warn("P2P: {}", LogSafe.text(w)));
        if (verdict.blocked()) {
            verdict.blockers().forEach(b -> P2PJoin.LOG.error("P2P tunnel not started: {}", LogSafe.text(b)));
            P2PJoin.LOG.error(world
                    ? "P2P: this world is in offline mode, so anyone with the code could join as anyone"
                    : "P2P: fix server.properties, or set host.allowOpenServer=true in config/" + Platform.get().configFile()
                            + " for a test server");
            setState(State.FAILED, "login settings would let anyone with the code in");
            notifyHost("Not opened to P2P", String.join("; ", verdict.blockers()));
            return;
        }
        String target;
        try {
            // A world was published by us on loopback (or by Open to LAN on every address): either
            // way the helper reaches it on loopback.
            target = TargetAddress.derive(world ? "127.0.0.1" : server.getLocalIp(), server.getPort(), InetAddress::getByName);
        } catch (IOException e) {
            failStart(e.getMessage());
            return;
        }
        List<String> args = new ArrayList<>(List.of("serve", "--target", target));
        if (world) {
            args.add("--ephemeral");
        } else {
            args.addAll(List.of(
                    "--key-file", dir.resolve(KEY_FILE).toString(),
                    "--token-file", dir.resolve(TOKEN_FILE).toString()));
        }
        args.addAll(List.of(
                "--port", String.valueOf(Config.HOST_UDP_PORT.get()),
                "--max-conns", String.valueOf(Config.MAX_CONNS.get())));
        String relay = Config.RELAY_URL.get();
        if (!relay.isBlank()) {
            args.add("--relay");
            args.add(relay);
        }
        PEERS.clear();
        setState(State.STARTING, target);
        try {
            int gen = ++generation;
            codeDir = dir;
            helper = Helper.start(STORE, "host", args, new Listener(dir, gen));
            P2PJoin.LOG.info("P2P tunnel starting for {}", LogSafe.text(target));
            TIMER.schedule(() -> readyDeadline(codeDir, gen), READY_DEADLINE_SECONDS, TimeUnit.SECONDS);
        } catch (IOException e) {
            failStart(e.getMessage());
        }
    }

    private static void failStart(String why) {
        P2PJoin.LOG.error("P2P tunnel not started: {}", LogSafe.text(why));
        setState(State.FAILED, why);
        notifyHost("Couldn't open to P2P", why);
    }

    /**
     * Singleplayer only: a message in the host's chat (nobody else's), sent on the server thread.
     * On a dedicated server it does nothing.
     */
    private static void tellHost(Component message) {
        MinecraftServer s = server;
        if (!world || s == null) {
            return;
        }
        s.execute(() -> {
            for (ServerPlayer p : s.getPlayerList().getPlayers()) {
                if (s.isSingleplayerOwner(p.nameAndId())) {
                    p.sendSystemMessage(message);
                }
            }
        });
    }

    /** Singleplayer news for the host: a toast when the client is listening, else a chat line. */
    private static void notifyHost(String title, String body) {
        Notifier n = notifier;
        if (!world) {
            return;
        }
        if (n != null) {
            n.notify(title, body);
        } else {
            tellHost(Component.literal("P2P: " + title + (body.isBlank() ? "" : ": " + body)));
        }
    }

    /** The code as a click-to-copy link that doesn't show it (see {@link CodeReply}). */
    private static MutableComponent copyLink(String c) {
        CodeReply.Reply reply = CodeReply.forChannel(CodeReply.Channel.PLAYER, c, null);
        return Component.literal(reply.text()).withStyle(style -> style.withUnderlined(true)
                .withClickEvent(new ClickEvent.CopyToClipboard(reply.copyValue()))
                .withHoverEvent(new HoverEvent.ShowText(Component.literal(
                        "Copies the code. It isn't shown so it stays out of chat logs."))));
    }

    /** Still STARTING for this helper after the deadline: stop it and report FAILED. */
    private static void readyDeadline(Path dir, int gen) {
        Helper h;
        synchronized (HostTunnel.class) {
            if (gen != generation || state != State.STARTING) {
                return;
            }
            h = helper;
            helper = null;
            generation++; // its exit callback must not overwrite FAILED
            deleteCodeFile(dir);
            setState(State.FAILED, "the helper was not ready within " + READY_DEADLINE_SECONDS + " s");
            notifyHost("Couldn't open to P2P", "It wasn't ready within " + READY_DEADLINE_SECONDS + " s. Try again.");
        }
        P2PJoin.LOG.error("P2P tunnel not ready within {} s; stopping it", READY_DEADLINE_SECONDS);
        if (h != null) {
            h.close();
        }
    }

    private record Listener(Path dir, int gen) implements Helper.Listener {
        @Override
        public void onEvent(HelperEvent e) {
            if (e instanceof HelperEvent.Ready r) {
                onReady(dir, gen, r);
                return;
            }
            // Peer news from a helper that was stopped or replaced must not touch the current list:
            // checked and applied under the same lock stop() takes to bump the generation and clear it.
            synchronized (HostTunnel.class) {
                if (gen != generation) {
                    return;
                }
                peerEvent(e);
            }
        }

        private void peerEvent(HelperEvent e) {
            switch (e) {
                case HelperEvent.PeerConnected p -> {
                    PEERS.connected(p.peer());
                    P2PJoin.LOG.debug("P2P peer {} admitted", p.peer());
                }
                case HelperEvent.PeerDisconnected p -> {
                    if (PEERS.disconnected(p.peer())) {
                        playersChanged();
                    }
                    P2PJoin.LOG.debug("P2P peer {} disconnected ({})", p.peer(), LogSafe.text(p.reason()));
                }
                case HelperEvent.ForwardClosed f -> {
                    if (PEERS.forwardClosed(f.peer(), f.localPort())) {
                        playersChanged();
                    }
                }
                case HelperEvent.Forward f -> {
                    PEERS.forward(f.peer(), HostPeers.endpoint(f.localIp(), f.localPort()));
                    P2PJoin.LOG.debug("P2P peer {} is connecting to Minecraft from {}:{}", f.peer(), f.localIp(), f.localPort());
                }
                case HelperEvent.PathChange p -> {
                    P2PJoin.LOG.debug("P2P peer {} is now {} (rtt {} ms)", p.peer(), p.path(), p.rttMs() == null ? "?" : p.rttMs());
                    if (PEERS.path(p.peer(), p.path(), p.rttMs()) && !world) {
                        P2PJoin.LOG.info("{}", statusLine());
                    }
                }
                case HelperEvent.Error err -> P2PJoin.LOG.error("P2P tunnel error: {}", LogSafe.text(err.message()));
                default -> { }
            }
        }

        @Override
        public void onExit(int exitCode, boolean requested) {
            synchronized (HostTunnel.class) {
                if (gen != generation) {
                    return; // an older helper; a newer one owns the state now
                }
                withdrawCode(dir);
                if (requested) {
                    setState(State.STOPPED, "");
                } else {
                    P2PJoin.LOG.error("P2P tunnel stopped unexpectedly (exit {}); players can't join by code until restart", exitCode);
                    setState(State.FAILED, "helper exited with code " + exitCode);
                    notifyHost("P2P stopped unexpectedly", "Friends can't join by code. Open to P2P again from the pause menu.");
                    helper = null;
                }
            }
        }
    }

    private static void onReady(Path dir, int gen, HelperEvent.Ready r) {
        synchronized (HostTunnel.class) {
            if (gen != generation || state != State.STARTING) {
                return;
            }
            if (dir != null) {
                try {
                    PrivateDir.writeAtomic(dir, CODE_FILE, r.code() + "\n");
                } catch (IOException e) {
                    P2PJoin.LOG.warn("Could not write {}: {}", CODE_FILE, LogSafe.text(e.getMessage()));
                }
            }
            code = r.code();
            codeRevision++;
            setState(State.READY, r.target());
        }
        if (dir == null) {
            onWorldReady(r);
            return;
        }
        P2PJoin.LOG.info("================ P2P JOIN CODE ================");
        P2PJoin.LOG.info("  P2P is ready (server {}). Get the join code (it is never logged):", JoinCode.shortId(r.code()));
        P2PJoin.LOG.info("    the file {}", dir.resolve(CODE_FILE));
        P2PJoin.LOG.info("    or /p2pjoin code: in game (click to copy) or over RCON");
        P2PJoin.LOG.info("  Give it only to people you want on the server: Multiplayer > Join by code.");
        P2PJoin.LOG.info("  /p2pjoin rotate makes a new code and locks out the old one.");
        if (!r.online()) {
            P2PJoin.LOG.warn("  No relay reached yet: players who can't connect directly may fail.");
        }
        if (!r.targetReachable()) {
            P2PJoin.LOG.warn("  Nothing answered on {}: players will not get through.", LogSafe.text(r.target()));
        }
        P2PJoin.LOG.info("===============================================");
    }

    /**
     * Singleplayer: the code is on the host's P2P screen (pause menu), never in chat or the log. With no
     * client listening for news (shouldn't happen in a singleplayer world), a click-to-copy chat link.
     */
    private static void onWorldReady(HelperEvent.Ready r) {
        P2PJoin.LOG.info("P2P: world open to P2P (server {}); the code is on the host's P2P screen, not in the log", JoinCode.shortId(r.code()));
        notifyHost("Your world is open to P2P", "Pause menu > P2P… shows the code to send friends.");
        if (!r.online()) {
            notifyHost("No relay reached yet", "Friends who can't connect directly may fail.");
        }
        if (!r.targetReachable()) {
            notifyHost("P2P can't reach your world", "Friends will not get through. Open to P2P again.");
        }
    }

    private static void deleteCodeFile(Path dir) {
        if (dir == null) {
            return;
        }
        try {
            Files.deleteIfExists(dir.resolve(CODE_FILE));
        } catch (IOException ignored) {
            // best effort
        }
    }

    private static void setState(State s, String why) {
        state = s;
        detail = why;
    }

    /**
     * Detach the helper and stop it. The code is withdrawn at once (screen, clipboard button, code file),
     * not when the helper's exit arrives: a reopen in between starts a new generation, which would make
     * the old exit callback ignored and leave the old code showing.
     */
    private static void stop() {
        Helper h;
        synchronized (HostTunnel.class) {
            h = helper;
            helper = null;
            if (h != null) {
                generation++; // the old helper's callbacks no longer touch the state
                withdrawCode(codeDir);
                setState(State.STOPPED, "");
            }
        }
        if (h != null) {
            P2PJoin.LOG.info("Stopping the P2P tunnel");
            h.close(); // waits for the exit
        }
    }

    /** Guarded by the class: no code any more, nobody counted, and the dedicated code file gone. */
    private static void withdrawCode(Path dir) {
        code = null;
        codeRevision++;
        PEERS.clear();
        deleteCodeFile(dir);
    }

    /** A normal stop (Save and Quit, quitting the game, /stop). */
    public static void onStopping(MinecraftServer s) {
        serverGone(s);
    }

    /**
     * Every stop ends here, including a crash in a server tick, which skips the stopping event (the
     * server's finally block still posts this one). Does nothing if onStopping already cleaned up.
     */
    public static void onStopped(MinecraftServer s) {
        serverGone(s);
    }

    /**
     * The server loop crashed (from a mixin on onServerCrash): stop its tunnel now, before the world
     * is saved and, in singleplayer, before the game itself crashes. The stopped event stays as the
     * fallback.
     */
    public static void serverCrashed(MinecraftServer s) {
        if (s == server) {
            P2PJoin.LOG.warn("P2P: the server crashed; stopping the tunnel");
        }
        serverGone(s);
    }

    /**
     * 26.3+: the world stopped listening (World Options set multiplayer Off, or a new port or scope, which
     * unpublishes before publishing again). The tunnel points at the old listener: close it, which also
     * revokes its code; Open to P2P again makes a fresh one for the new listener. A dedicated server or a
     * world that isn't open to P2P is left alone.
     */
    public static void worldUnpublished(MinecraftServer s) {
        synchronized (HostTunnel.class) {
            if (!world || s == null || s != server) {
                return;
            }
        }
        P2PJoin.LOG.info("P2P: the world stopped listening; closing its tunnel");
        notifyHost("Closed to P2P", "The multiplayer setting changed. "
                + "Open to P2P again for a new code.");
        serverGone(s);
    }

    /** Stop the tunnel that belongs to this server, once; later calls and other servers are ignored. */
    static void serverGone(MinecraftServer s) {
        synchronized (HostTunnel.class) {
            if (s == null || s != server) {
                return;
            }
            server = null; // claimed: a second event for this server returns above
        }
        stop();
        synchronized (HostTunnel.class) {
            world = false;
        }
    }

    /**
     * Who may run a host command: on a dedicated server (or with no server, e.g. when functions are
     * compiled) the permission level; in singleplayer only the world's host.
     */
    private static Predicate<CommandSourceStack> host(PermissionCheck level) {
        Predicate<CommandSourceStack> op = Commands.hasPermission(level);
        return src -> src.getServer() == null || src.getServer().isDedicatedServer() ? op.test(src) : isWorldHost(src);
    }

    /** The player who owns this singleplayer world (false on a dedicated server). */
    static boolean isWorldHost(CommandSourceStack src) {
        MinecraftServer s = src.getServer();
        ServerPlayer p = src.getPlayer();
        return s != null && !s.isDedicatedServer() && p != null && s.isSingleplayerOwner(p.nameAndId());
    }

    /** Make a new access token (new code); everyone holding the old code is locked out. */
    private static String rotate() throws IOException {
        if (server == null) {
            throw new IOException("the P2P tunnel is not set up on this server");
        }
        stop();
        if (!world) {
            Files.deleteIfExists(PrivateDir.ensure(P2PJoin.workDir(), true).resolve(TOKEN_FILE));
        }
        start();
        return world
                ? "P2P: old code revoked; the new one is on your P2P screen (pause menu) once ready."
                : "P2P: old code revoked; the new one is shown by /p2pjoin code once ready.";
    }

    /** Bare /p2pjoin and /p2pjoin help: usage, for anyone (it holds nothing secret). */
    private static int help(com.mojang.brigadier.context.CommandContext<CommandSourceStack> ctx) {
        ctx.getSource().sendSuccess(() -> Component.literal(CommandHelp.text()), false);
        return 1;
    }

    /**
     * A host subcommand: who may run it is checked when it runs, on every version. Up to 26.3 it is also
     * the node's requirement, so the subcommand stays hidden from those who can't run it; 26.4 accepts only
     * vanilla permission levels there (they are sent to clients), and ours also asks whether the player
     * owns the singleplayer world.
     */
    private static com.mojang.brigadier.builder.LiteralArgumentBuilder<CommandSourceStack> sub(String name,
            Predicate<CommandSourceStack> who, com.mojang.brigadier.Command<CommandSourceStack> run) {
        com.mojang.brigadier.builder.LiteralArgumentBuilder<CommandSourceStack> b = Commands.literal(name);
        //? if <26.4 {
        b.requires(who);
        //?}
        return b.executes(ctx -> {
            if (!who.test(ctx.getSource())) {
                ctx.getSource().sendFailure(Component.literal("P2P: you can't run /" + CommandHelp.ROOT + " " + name + " here"));
                return 0;
            }
            return run.run(ctx);
        });
    }

    /** /p2pjoin, registered from the loader's command event. */
    public static void registerCommands(CommandDispatcher<CommandSourceStack> d) {
        d.register(Commands.literal(CommandHelp.ROOT)
                .executes(HostTunnel::help)
                .then(Commands.literal(CommandHelp.HELP).executes(HostTunnel::help))
                .then(sub(CommandHelp.CODE, host(ADMINS), ctx -> {
                            String c = code;
                            CommandSourceStack src = ctx.getSource();
                            if (c == null) {
                                String msg = "P2P tunnel is " + state + (detail.isBlank() ? "" : ": " + detail);
                                src.sendSuccess(() -> Component.literal(msg), false);
                                return 0;
                            }
                            if (world) {
                                // Singleplayer: the code stays out of chat, even as a click payload.
                                src.sendSuccess(() -> Component.literal("P2P: your code is on the P2P screen: pause menu > P2P…"), false);
                                return 1;
                            }
                            CodeReply.Channel ch = src.isPlayer() ? CodeReply.Channel.PLAYER
                                    : ((net.martipops.p2pjoin.mixin.CommandSourceStackAccessor) src).p2pjoin$source() instanceof RconConsoleSource
                                    ? CodeReply.Channel.RCON
                                    : CodeReply.Channel.CONSOLE;
                            MutableComponent shown = ch == CodeReply.Channel.PLAYER ? copyLink(c)
                                    : Component.literal(CodeReply.forChannel(ch, c, P2PJoin.workDir().resolve(CODE_FILE)).text());
                            src.sendSuccess(() -> shown, false);
                            return 1;
                        }))
                .then(sub(CommandHelp.STATUS, host(GAMEMASTERS), ctx -> {
                            String msg = HostPeers.statusText(stateText(), PEERS.players())
                                    + (state == State.READY || detail.isBlank() ? "" : " (" + detail + ")");
                            ctx.getSource().sendSuccess(() -> Component.literal(msg), false);
                            return state == State.READY ? 1 : 0;
                        }))
                .then(sub(CommandHelp.ROTATE, host(OWNERS), ctx -> {
                            try {
                                String msg = rotate();
                                ctx.getSource().sendSuccess(() -> Component.literal(msg), true);
                                return 1;
                            } catch (IOException e) {
                                ctx.getSource().sendFailure(Component.literal("P2P: " + e.getMessage()));
                                return 0;
                            }
                        }))
                .then(sub(CommandHelp.STOP, HostTunnel::isWorldHost, ctx -> {
                            if (!isOpenWorld(ctx.getSource().getServer())) {
                                ctx.getSource().sendFailure(Component.literal("P2P: this world isn't open to P2P"));
                                return 0;
                            }
                            stop();
                            ctx.getSource().sendSuccess(() -> Component.literal(
                                    "P2P: closed. The old code no longer works; Open to P2P again for a new one."), false);
                            return 1;
                        })));
    }
}
