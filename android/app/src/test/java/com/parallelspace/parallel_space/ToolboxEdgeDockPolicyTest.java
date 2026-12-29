package com.parallelspace.parallel_space;

public class ToolboxEdgeDockPolicyTest {
    private static int failed = 0;

    public static void main(String[] args) {
        decidesSnapSide();
        computesSnapAndDockCoordinates();
        roundTripsDockAndUndockY();
        detectsQuickDockNearEdge();
        parsesSideNamesSafely();
        if (failed > 0) {
            System.exit(1);
        }
        System.out.println("ToolboxEdgeDockPolicyTest PASSED");
    }

    private static void decidesSnapSide() {
        check(ToolboxEdgeDockPolicy.decideSide(100, 144, 1080) == ToolboxEdgeDockPolicy.Side.LEFT,
                "left half chooses LEFT");
        check(ToolboxEdgeDockPolicy.decideSide(500, 144, 1080) == ToolboxEdgeDockPolicy.Side.RIGHT,
                "right half chooses RIGHT");
        check(ToolboxEdgeDockPolicy.decideSide(0, 144, 0) == ToolboxEdgeDockPolicy.Side.RIGHT,
                "invalid screen width defaults RIGHT");
    }

    private static void computesSnapAndDockCoordinates() {
        check(ToolboxEdgeDockPolicy.snapBubbleX(ToolboxEdgeDockPolicy.Side.LEFT, 1080, 144, 18) == 18,
                "left bubble snap X");
        check(ToolboxEdgeDockPolicy.snapBubbleX(ToolboxEdgeDockPolicy.Side.RIGHT, 1080, 144, 18) == 918,
                "right bubble snap X");
        check(ToolboxEdgeDockPolicy.dockedTabX(ToolboxEdgeDockPolicy.Side.LEFT, 1080, 66) == 0,
                "left docked tab flush at 0");
        check(ToolboxEdgeDockPolicy.dockedTabX(ToolboxEdgeDockPolicy.Side.RIGHT, 1080, 66) == 1014,
                "right docked tab flush at sw - tabW");
    }

    private static void roundTripsDockAndUndockY() {
        int tabY = ToolboxEdgeDockPolicy.dockedTabY(500, 144, 174, 100, 2000);
        check(tabY == 485, "dockedTabY centers relative to bubble");
        int bubbleY = ToolboxEdgeDockPolicy.undockBubbleY(tabY, 144, 174, 100, 2000);
        check(bubbleY == 500, "undockBubbleY restores original bubble Y");
        check(ToolboxEdgeDockPolicy.clampY(20, 100, 2000) == 100, "clampY enforces minY");
        check(ToolboxEdgeDockPolicy.clampY(2500, 100, 2000) == 2000, "clampY enforces maxY");
    }

    private static void detectsQuickDockNearEdge() {
        check(ToolboxEdgeDockPolicy.shouldQuickDockOnRelease(10, 1080, 144),
                "release near left edge quick-docks");
        check(ToolboxEdgeDockPolicy.shouldQuickDockOnRelease(900, 1080, 144),
                "release near right edge quick-docks");
        check(!ToolboxEdgeDockPolicy.shouldQuickDockOnRelease(300, 1080, 144),
                "release in middle waits for idle delay");
    }

    private static void parsesSideNamesSafely() {
        check(ToolboxEdgeDockPolicy.parseSide("LEFT") == ToolboxEdgeDockPolicy.Side.LEFT, "LEFT parses");
        check(ToolboxEdgeDockPolicy.parseSide("left") == ToolboxEdgeDockPolicy.Side.LEFT, "lowercase left parses");
        check(ToolboxEdgeDockPolicy.parseSide(null) == ToolboxEdgeDockPolicy.Side.RIGHT, "null defaults RIGHT");
        check(ToolboxEdgeDockPolicy.parseSide("unknown") == ToolboxEdgeDockPolicy.Side.RIGHT, "unknown defaults RIGHT");
    }

    private static void check(boolean ok, String message) {
        if (!ok) {
            failed++;
            System.err.println("FAIL " + message);
        }
    }
}
