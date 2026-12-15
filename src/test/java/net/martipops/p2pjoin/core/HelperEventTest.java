package net.martipops.p2pjoin.core;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

/** P3: helper output is validated before anything acts on it. */
class HelperEventTest {
    static final String CODE = "a".repeat(52) + "." + "b".repeat(24);

    @Test
    void parsesValidEvents() throws Exception {
        assertEquals(new HelperEvent.Listening(4321), HelperEvent.parse("{\"event\":\"listening\",\"port\":4321}"));
        var r = (HelperEvent.Ready) HelperEvent.parse("{\"event\":\"ready\",\"code\":\"" + CODE
                + "\",\"online\":true,\"target\":\"127.0.0.1:25565\",\"target_reachable\":false,\"port\":5}");
        assertEquals(CODE, r.code());
        assertFalse(r.targetReachable());
        assertEquals(new HelperEvent.PathChange("server", "direct", null),
                HelperEvent.parse("{\"event\":\"path\",\"peer\":\"server\",\"path\":\"direct\",\"rtt_ms\":null}"));
        assertEquals(new HelperEvent.Streams(2), HelperEvent.parse("{\"event\":\"streams\",\"active\":2}"));
        assertEquals(new HelperEvent.Stopping(), HelperEvent.parse("{\"event\":\"stopping\"}"));
    }

    @Test
    void parsesTheDialAndStreamEvents() throws Exception {
        assertEquals(new HelperEvent.Dial(50001, true, ""), HelperEvent.parse("{\"event\":\"dial\",\"port\":50001,\"ok\":true}"));
        assertEquals(new HelperEvent.Dial(50002, false, "timed out"),
                HelperEvent.parse("{\"event\":\"dial\",\"port\":50002,\"ok\":false,\"message\":\"timed out\"}"));
        assertEquals(new HelperEvent.Forward("ab", 40000, "10.0.0.2"),
                HelperEvent.parse("{\"event\":\"forward\",\"peer\":\"ab\",\"local_port\":40000,\"local_ip\":\"10.0.0.2\"}"));
        assertEquals(new HelperEvent.ForwardClosed("ab", 40000),
                HelperEvent.parse("{\"event\":\"forward_closed\",\"peer\":\"ab\",\"local_port\":40000}"));
        assertThrows(HelperEvent.Invalid.class, () -> HelperEvent.parse(
                "{\"event\":\"forward\",\"peer\":\"ab\",\"local_port\":40000,\"local_ip\":\"evil.example\"}"),
                "a literal address, never a name");
        assertThrows(HelperEvent.Invalid.class, () -> HelperEvent.parse("{\"event\":\"dial\",\"port\":1,\"ok\":false}"),
                "a failure says why");
    }

    @Test
    void rejectsBadPorts() {
        for (String port : new String[] {"0", "65536", "-1", "1.5", "\"80\"", "null", "99999999999999999999"}) {
            assertThrows(HelperEvent.Invalid.class, () -> HelperEvent.parse("{\"event\":\"listening\",\"port\":" + port + "}"), port);
        }
    }

    @Test
    void rejectsUnknownMissingOrMistyped() {
        String[] bad = {
            "", "not json", "[1]", "{}", "{\"event\":\"explode\"}", "{\"event\":5}",
            "{\"event\":\"ready\",\"code\":\"short\",\"online\":true,\"target\":\"x\",\"target_reachable\":true}",
            "{\"event\":\"ready\",\"code\":\"" + CODE + "\",\"online\":\"yes\",\"target\":\"x\",\"target_reachable\":true}",
            "{\"event\":\"ready\",\"code\":\"" + CODE + "\",\"online\":true,\"target\":\"x\"}",
            "{\"event\":\"path\",\"peer\":\"../../x\",\"path\":\"direct\"}",
            "{\"event\":\"path\",\"peer\":\"server\",\"path\":\"teleport\"}",
            "{\"event\":\"streams\",\"active\":-1}",
        };
        for (String line : bad) {
            assertThrows(HelperEvent.Invalid.class, () -> HelperEvent.parse(line), line);
        }
    }

    @Test
    void clipsLongMessages() throws Exception {
        var e = (HelperEvent.Error) HelperEvent.parse("{\"event\":\"error\",\"message\":\"" + "x".repeat(5000) + "\"}");
        assertTrue(e.message().length() <= HelperEvent.MAX_MESSAGE + 1);
        assertFalse(e.fatal());
    }
}
