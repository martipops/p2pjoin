package net.martipops.p2pjoin.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class SideButtonTest {
    private static final int ROW = 204;
    private static final int W = 80;

    /** The pause menu row is centered: [center - 102, center + 102]. */
    private static SideButton.Pos at(int screenWidth) {
        int left = screenWidth / 2 - ROW / 2;
        return SideButton.place(screenWidth, left, left + ROW, 120, W);
    }

    @Test
    void rightOfTheRowWhenItFits() {
        SideButton.Pos p = at(427);
        assertEquals(427 / 2 + ROW / 2 + SideButton.GAP, p.x());
        assertEquals(120, p.y());
    }

    @Test
    void neverOffScreenAtAnyWidth() {
        for (int w = 210; w <= 1000; w++) {
            SideButton.Pos p = at(w);
            assertTrue(p.x() >= SideButton.MARGIN && p.x() + W <= Math.max(w, ROW + 2 * W), "width " + w + " x " + p.x());
            int left = w / 2 - ROW / 2;
            boolean overlaps = p.y() == 120 && p.x() < left + ROW && p.x() + W > left;
            assertFalse(overlaps, "width " + w + ": on top of the row");
        }
    }

    @Test
    void theCornerWhenNeitherSideFits() {
        SideButton.Pos p = at(300);
        assertEquals(new SideButton.Pos(SideButton.MARGIN, SideButton.MARGIN), p);
    }
}
