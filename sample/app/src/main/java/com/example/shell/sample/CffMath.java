package com.example.shell.sample;

/** 第二个 CFF 覆盖类：无 try/catch 的工具方法。 */
public final class CffMath {
    private CffMath() {
    }

    public static int clamp(int value, int low, int high) {
        if (value < low) {
            return low;
        }
        if (value > high) {
            return high;
        }
        return value;
    }

    public static int sign(int value) {
        if (value > 0) {
            return 1;
        }
        if (value < 0) {
            return -1;
        }
        return 0;
    }
}
