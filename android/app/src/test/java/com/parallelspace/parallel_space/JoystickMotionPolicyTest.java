package com.parallelspace.parallel_space;

/**
 * JoystickMotionPolicy 纯 Java 单元测试。
 */
public final class JoystickMotionPolicyTest {
    private static int failed;

    public static void main(String[] args) {
        presetsCheck();
        deadzoneAndThrottleCheck();
        cardinalBearingsAndDistanceCheck();
        clampAndWrapCheck();
        if (failed > 0) {
            System.err.println(failed + " assertion(s) failed");
            System.exit(1);
        }
        System.out.println("JoystickMotionPolicyTest ok");
    }

    private static void presetsCheck() {
        check(JoystickMotionPolicy.presetCount() == 4, "4 presets");
        check(JoystickMotionPolicy.normalizePreset(-1) == 0, "negative clamps to 0");
        check(JoystickMotionPolicy.normalizePreset(9) == 3, "overflow clamps to 3");
        check(Math.abs(JoystickMotionPolicy.speedForPreset(0) - 1.4f) < 1e-4, "walk 1.4");
        check(Math.abs(JoystickMotionPolicy.speedForPreset(1) - 3.2f) < 1e-4, "run 3.2");
        check(Math.abs(JoystickMotionPolicy.speedForPreset(2) - 5.5f) < 1e-4, "bike 5.5");
        check(Math.abs(JoystickMotionPolicy.speedForPreset(3) - 13.9f) < 1e-4, "drive 13.9");
        check("步行".equals(JoystickMotionPolicy.labelForPreset(0)), "walk label");
        check("驾车".equals(JoystickMotionPolicy.labelForPreset(3)), "drive label");
    }

    private static void deadzoneAndThrottleCheck() {
        JoystickMotionPolicy.StepResult idle = JoystickMotionPolicy.step(
                39.9087, 116.3975, 42f, 0.08, -0.05, 5.5f, 0.2);
        check(!idle.moving && idle.speed == 0f, "inside deadzone is stationary");
        check(Math.abs(idle.lat - 39.9087) < 1e-9 && Math.abs(idle.lng - 116.3975) < 1e-9, "coords unchanged");
        check(Math.abs(idle.bearing - 42f) < 1e-4, "bearing preserved when idle");

        JoystickMotionPolicy.StepResult half = JoystickMotionPolicy.step(
                39.9087, 116.3975, 0f, 0.0, -0.56, 10f, 0.2);
        JoystickMotionPolicy.StepResult full = JoystickMotionPolicy.step(
                39.9087, 116.3975, 0f, 0.0, -1.0, 10f, 0.2);
        check(half.moving && half.speed > 0f && half.speed < 5f, "non-linear half push gives < 50% speed");
        check(full.moving && Math.abs(full.speed - 10f) < 1e-4, "full push gives max speed");
    }

    private static void cardinalBearingsAndDistanceCheck() {
        JoystickMotionPolicy.StepResult north = JoystickMotionPolicy.step(0.0, 0.0, 0f, 0.0, -1.0, 10f, 1.0);
        check(north.moving && Math.abs(north.bearing - 0f) < 0.1f && north.lat > 0.0 && Math.abs(north.lng) < 1e-9,
                "north bearing 0");

        JoystickMotionPolicy.StepResult east = JoystickMotionPolicy.step(0.0, 0.0, 0f, 1.0, 0.0, 10f, 1.0);
        check(east.moving && Math.abs(east.bearing - 90f) < 0.1f && east.lng > 0.0 && Math.abs(east.lat) < 1e-9,
                "east bearing 90");

        JoystickMotionPolicy.StepResult south = JoystickMotionPolicy.step(0.0, 0.0, 0f, 0.0, 1.0, 10f, 1.0);
        check(south.moving && Math.abs(south.bearing - 180f) < 0.1f && south.lat < 0.0 && Math.abs(south.lng) < 1e-9,
                "south bearing 180");

        JoystickMotionPolicy.StepResult west = JoystickMotionPolicy.step(0.0, 0.0, 0f, -1.0, 0.0, 10f, 1.0);
        check(west.moving && Math.abs(west.bearing - 270f) < 0.1f && west.lng < 0.0 && Math.abs(west.lat) < 1e-9,
                "west bearing 270");

        double expectedDeg = 10.0 / 111319.9;
        check(Math.abs(north.lat - expectedDeg) < 1e-9, "10m north step distance matches");
    }

    private static void clampAndWrapCheck() {
        JoystickMotionPolicy.StepResult wrapped = JoystickMotionPolicy.step(
                0.0, 179.99999, 0f, 1.0, 0.0, 50f, 1.0);
        check(wrapped.lng >= -180.0 && wrapped.lng < 0.0, "lng wraps across +180");

        JoystickMotionPolicy.StepResult clamped = JoystickMotionPolicy.step(
                85.0, 0.0, 0f, 0.0, -1.0, 50f, 1.0);
        check(clamped.lat <= 85.0, "lat clamps at 85");
    }

    private static void check(boolean cond, String msg) {
        if (!cond) {
            failed++;
            System.err.println("FAIL: " + msg);
        }
    }
}
