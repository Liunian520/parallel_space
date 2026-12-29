package com.parallelspace.parallel_space;

/**
 * Pure-Java geometry and timing policy for floating toolbox side-edge snapping & docking.
 */
public final class ToolboxEdgeDockPolicy {

    public enum Side {
        LEFT,
        RIGHT
    }

    public static final long IDLE_DOCK_DELAY_MS = 2_200L;
    public static final long COLLAPSE_DOCK_DELAY_MS = 650L;
    public static final long EDGE_RELEASE_DOCK_DELAY_MS = 350L;
    public static final float RELEASE_EDGE_DOCK_RATIO = 0.08f;
    public static final float DEFAULT_Y_FRACTION = 0.25f;

    private ToolboxEdgeDockPolicy() {
    }

    public static Side decideSide(int curX, int bubbleSize, int screenWidth) {
        if (screenWidth <= 0) {
            return Side.RIGHT;
        }
        int centerX = curX + Math.max(0, bubbleSize) / 2;
        return centerX < (screenWidth / 2) ? Side.LEFT : Side.RIGHT;
    }

    public static int clampY(int rawY, int minY, int maxY) {
        int safeMax = Math.max(minY, maxY);
        if (rawY < minY) return minY;
        if (rawY > safeMax) return safeMax;
        return rawY;
    }

    public static int snapBubbleX(Side side, int screenWidth, int bubbleSize, int margin) {
        int safeMargin = Math.max(0, margin);
        if (side == Side.LEFT) {
            return safeMargin;
        }
        return Math.max(0, screenWidth - Math.max(0, bubbleSize) - safeMargin);
    }

    public static int dockedTabX(Side side, int screenWidth, int tabWidth) {
        if (side == Side.LEFT) {
            return 0;
        }
        return Math.max(0, screenWidth - Math.max(0, tabWidth));
    }

    public static int dockedTabY(int bubbleY, int bubbleSize, int tabHeight, int minY, int maxY) {
        int centered = bubbleY + (bubbleSize - tabHeight) / 2;
        return clampY(centered, minY, maxY);
    }

    public static int undockBubbleY(int tabY, int bubbleSize, int tabHeight, int minY, int maxY) {
        int centered = tabY - (bubbleSize - tabHeight) / 2;
        return clampY(centered, minY, maxY);
    }

    public static boolean shouldQuickDockOnRelease(int rawX, int screenWidth, int bubbleSize) {
        if (screenWidth <= bubbleSize || screenWidth <= 0) {
            return false;
        }
        int edgeZone = Math.round(screenWidth * RELEASE_EDGE_DOCK_RATIO);
        return rawX <= edgeZone || (rawX + Math.max(0, bubbleSize)) >= (screenWidth - edgeZone);
    }

    public static Side parseSide(String raw) {
        if (raw != null && "LEFT".equalsIgnoreCase(raw.trim())) {
            return Side.LEFT;
        }
        return Side.RIGHT;
    }
}
