package net.martipops.p2pjoin.core;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * One line of helper output, parsed strictly. Unknown event types, missing or mistyped fields, and
 * out-of-range values are rejected before anything acts on them.
 */
public sealed interface HelperEvent {
    Pattern PEER = Pattern.compile("[0-9a-f]{1,64}|server");
    Pattern PATH = Pattern.compile("direct|relay|unknown");
    /** An IPv4 or IPv6 literal, as Rust prints one. */
    Pattern IP = Pattern.compile("[0-9a-fA-F:.]{2,45}");
    int MAX_MESSAGE = 500;

    record Ready(String code, boolean online, String target, boolean targetReachable) implements HelperEvent {}
    record Listening(int port) implements HelperEvent {}
    record Connected(String path) implements HelperEvent {}
    record PathChange(String peer, String path, Long rttMs) implements HelperEvent {}
    record PeerConnected(String peer) implements HelperEvent {}
    record PeerDisconnected(String peer, String reason) implements HelperEvent {}
    /** {@code localIp}: the address Minecraft sees the player come from (a literal IP), with {@code localPort}. */
    record Forward(String peer, int localPort, String localIp) implements HelperEvent {}
    /** A forwarded stream ended: the player behind that port, if any, is gone. */
    record ForwardClosed(String peer, int localPort) implements HelperEvent {}
    /** Client side: what happened to the local socket from {@code port}: reached the host, or why not. */
    record Dial(int port, boolean ok, String message) implements HelperEvent {}
    record Streams(int active) implements HelperEvent {}
    record Error(boolean fatal, String message) implements HelperEvent {}
    record Stopping() implements HelperEvent {}

    final class Invalid extends Exception {
        public Invalid(String msg) {
            super(msg);
        }
    }

    static HelperEvent parse(String line) throws Invalid {
        JsonObject o;
        try {
            JsonElement e = JsonParser.parseString(line);
            if (!e.isJsonObject()) {
                throw new Invalid("not a JSON object");
            }
            o = e.getAsJsonObject();
        } catch (RuntimeException e) {
            throw new Invalid("not JSON");
        }
        String type = str(o, "event");
        return switch (type) {
            case "ready" -> {
                String code = str(o, "code");
                if (JoinCode.parse(code) == null) {
                    throw new Invalid("ready.code is not a join code");
                }
                yield new Ready(code, bool(o, "online"), str(o, "target"), bool(o, "target_reachable"));
            }
            case "listening" -> new Listening(port(o, "port"));
            case "connected" -> new Connected(matching(o, "path", PATH));
            case "path" -> new PathChange(matching(o, "peer", PEER), matching(o, "path", PATH), optLong(o, "rtt_ms"));
            case "peer_connected" -> new PeerConnected(matching(o, "peer", PEER));
            case "peer_disconnected" -> new PeerDisconnected(matching(o, "peer", PEER), clip(str(o, "reason")));
            case "forward" -> new Forward(matching(o, "peer", PEER), port(o, "local_port"), matching(o, "local_ip", IP));
            case "forward_closed" -> new ForwardClosed(matching(o, "peer", PEER), port(o, "local_port"));
            case "dial" -> {
                boolean ok = bool(o, "ok");
                yield new Dial(port(o, "port"), ok, ok ? "" : clip(str(o, "message")));
            }
            case "streams" -> {
                long n = integer(o, "active");
                if (n < 0 || n > 100_000) {
                    throw new Invalid("streams.active out of range");
                }
                yield new Streams((int) n);
            }
            case "error" -> new Error(o.has("fatal") && bool(o, "fatal"), clip(str(o, "message")));
            case "stopping" -> new Stopping();
            default -> throw new Invalid("unknown event type");
        };
    }

    private static JsonPrimitive prim(JsonObject o, String k) throws Invalid {
        JsonElement e = o.get(k);
        if (e == null || !e.isJsonPrimitive()) {
            throw new Invalid("missing " + k);
        }
        return e.getAsJsonPrimitive();
    }

    private static String str(JsonObject o, String k) throws Invalid {
        JsonPrimitive p = prim(o, k);
        if (!p.isString()) {
            throw new Invalid(k + " is not a string");
        }
        return p.getAsString();
    }

    private static boolean bool(JsonObject o, String k) throws Invalid {
        JsonPrimitive p = prim(o, k);
        if (!p.isBoolean()) {
            throw new Invalid(k + " is not a boolean");
        }
        return p.getAsBoolean();
    }

    private static long integer(JsonObject o, String k) throws Invalid {
        JsonPrimitive p = prim(o, k);
        if (!p.isNumber()) {
            throw new Invalid(k + " is not a number");
        }
        try {
            return p.getAsBigDecimal().longValueExact();
        } catch (ArithmeticException e) {
            throw new Invalid(k + " is not an integer");
        }
    }

    private static int port(JsonObject o, String k) throws Invalid {
        long p = integer(o, k);
        if (p < 1 || p > 65535) {
            throw new Invalid(k + " is not a port");
        }
        return (int) p;
    }

    private static Long optLong(JsonObject o, String k) throws Invalid {
        JsonElement e = o.get(k);
        if (e == null || e.isJsonNull()) {
            return null;
        }
        return integer(o, k);
    }

    private static String matching(JsonObject o, String k, Pattern p) throws Invalid {
        String s = str(o, k);
        if (!p.matcher(s).matches()) {
            throw new Invalid(k + " has an unexpected value");
        }
        return s;
    }

    static String clip(String s) {
        return s.length() <= MAX_MESSAGE ? s : s.substring(0, MAX_MESSAGE) + "…";
    }

    static Optional<HelperEvent> tryParse(String line) {
        try {
            return Optional.of(parse(line));
        } catch (Invalid e) {
            return Optional.empty();
        }
    }
}
