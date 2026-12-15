package net.martipops.p2pjoin.core;

/**
 * Where a small button goes beside a row of the pause menu: right of the row if it fits on screen,
 * else left of it, else in the top-left corner. A plain function so it is tested without a screen.
 */
public final class SideButton {
    public static final int GAP = 4;
    public static final int MARGIN = 4;

    public record Pos(int x, int y) {}

    private SideButton() {}

    public static Pos place(int screenWidth, int rowLeft, int rowRight, int rowY, int width) {
        if (rowRight + GAP + width <= screenWidth - MARGIN) {
            return new Pos(rowRight + GAP, rowY);
        }
        if (rowLeft - GAP - width >= MARGIN) {
            return new Pos(rowLeft - GAP - width, rowY);
        }
        return new Pos(MARGIN, MARGIN);
    }
}
