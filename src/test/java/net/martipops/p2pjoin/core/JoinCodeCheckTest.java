package net.martipops.p2pjoin.core;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

/** The Join by code box takes a code however it was copied, and says plainly when it isn't one. */
class JoinCodeCheckTest {
    static final String CODE = "abcdefghijklmnopqrstuvwxyz234567".repeat(2).substring(0, 52) + "." + "q".repeat(24);

    @Test
    void forgivingPaste() {
        assertEquals(CODE, JoinCode.findIn(CODE));
        assertEquals(CODE, JoinCode.findIn("  " + CODE.toUpperCase() + ".p2p\n"));
        assertEquals(CODE, JoinCode.findIn("my code: " + CODE + " (don't share it)"));
        assertEquals(CODE, JoinCode.findIn(CODE.substring(0, 30) + "\n" + CODE.substring(30))); // wrapped by a chat app
        assertEquals(CODE, JoinCode.findIn(CODE.substring(0, 30) + " " + CODE.substring(30)));
        assertEquals(CODE, JoinCode.findIn("here it is " + CODE.substring(0, 40) + "\n" + CODE.substring(40) + " have fun"),
                "wrapped, with words on both sides");
        assertEquals(CODE, JoinCode.findIn("code:\n" + CODE.substring(0, 20) + " " + CODE.substring(20, 60) + "\n" + CODE.substring(60) + ".p2p!"));
        assertNull(JoinCode.findIn("mc.example.net"));
        assertNull(JoinCode.findIn(null));
    }

    @Test
    void checks() {
        assertEquals(JoinCode.Check.EMPTY, JoinCode.check("  "));
        assertEquals(JoinCode.Check.OK, JoinCode.check(CODE));
        assertEquals(JoinCode.Check.CUT_OFF, JoinCode.check(CODE.substring(0, 60)));
        assertEquals(JoinCode.Check.CUT_OFF, JoinCode.check(CODE.substring(5)));
        assertEquals(JoinCode.Check.NOT_A_CODE, JoinCode.check("mc.example.net"));
        assertEquals(JoinCode.Check.NOT_A_CODE, JoinCode.check("hello"));
    }

    @Test
    void everyCheckAndFailureHasAPlainNextStep() {
        for (JoinCode.Check c : JoinCode.Check.values()) {
            JoinProblem.Plain p = JoinProblem.of(c);
            assertFalse(p.what().isBlank(), c.name());
            assertTrue(c == JoinCode.Check.OK || !p.todo().isBlank(), c.name());
        }
        assertEquals("Couldn't reach your friend's world.", JoinProblem.of("timed out (retrying in 3s)").what());
        assertEquals("Too many P2P worlds open at once.", JoinProblem.of("too many P2P servers open at once (4)").what());
        assertEquals("P2P Join couldn't start its connection helper.", JoinProblem.of("the P2P helper did not start in time").what());
        assertEquals("Couldn't connect.", JoinProblem.of("something new").what());
        assertFalse(JoinProblem.of((String) null).todo().isBlank());
    }
}
