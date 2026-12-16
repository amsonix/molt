package com.example.shell.sample;

import android.util.Log;

/**
 * DEX flatten 语义压力夹具。
 *
 * 与 {@link FlattenProbe} 的小型专项探针不同，这里覆盖更宽的形态：int/float/wide、
 * 引用/字段/数组、check-cast/instance-of/new-instance/new-array、invoke 参数与返回、
 * switch、throw、多 catch、try/finally、fill-array-data、较大寄存器压力。
 * 每个方法的结果都打到 `molt-stress` 标签；用同一个示例 APK 分别关闭/开启 DEX flatten
 * 运行并比较标签输出即可得到逐方法语义差分。
 */
public final class StressProbe {

    private static final String TAG = "molt-stress";

    private StressProbe() {
    }

    private static final class Box {
        int value;

        Box(int value) {
            this.value = value;
        }

        int get() {
            return value;
        }
    }

    private static int intFlow(int value) {
        int total = 0;
        for (int i = 0; i < value; i++) {
            if ((i & 1) == 0) {
                total += i;
            } else {
                total -= i;
            }
        }
        if (value < 0) {
            return -total;
        }
        return total;
    }

    private static int floatMix(int a, float b) {
        float x = a * 0.5f + b;
        if (x > 2.0f) {
            return (int) (x * 100.0f);
        }
        return (int) (x * -100.0f);
    }

    private static long wideMix(int a, long b, double c) {
        long x = b + a;
        if (c > 1.5) {
            x += (long) (c * 2.0);
        } else {
            x -= a;
        }
        return x;
    }

    private static int charShortFlow(byte b, char c, short s) {
        int x = b + c + s;
        if ((x & 1) == 0) {
            return x / 2;
        }
        return x * 2;
    }

    private static int referenceFlow(Object object, int[] values) {
        Box local = new Box(3);
        int result = local.get();
        if (object instanceof Box) {
            Box box = (Box) object;
            result += box.get();
        } else if (object instanceof String) {
            result -= ((String) object).length();
        }
        if (values != null && values.length > 0) {
            values[0] = result + values[0];
            result = values[values.length - 1] + values[0];
        }
        return result;
    }

    private static int arrayFlow(int a, int b) {
        int[] literal = {3, 1, 4, 1, 5, 9, 2, 6};
        int[] fresh = new int[] {a, b, a + b};
        int[] allocated = new int[3];
        allocated[0] = a;
        allocated[2] = b;
        return literal[(a + b) & 7] + fresh[2] + allocated[2] + fresh.length + allocated.length;
    }

    private static int filledArray(int a, int b) {
        int[] values = new int[] {a + 1, b + 2, a + b + 3};
        int[] fixed = new int[] {1, 2, 3, 4};
        return values[0] + values[1] + values[2] + fixed[a & 3] + fixed.length;
    }

    private static long helperLong(long a, double b) {
        return a + (long) b;
    }

    private static double helperDouble(long a, double b) {
        return a * 0.5 + b;
    }

    private static int helperInt(long a) {
        return (int) a;
    }

    private static long invokeFlow(long a, double b, String text, int[] values) {
        long x = helperLong(a, b);
        double y = helperDouble(a, b);
        return x + (long) y + text.length() + values.length + helperInt(a);
    }

    private static int packedSwitch(int value) {
        switch (value) {
            case 1: return 11;
            case 2: return 22;
            case 3: return 33;
            case 4: return 44;
            case 5: return 55;
            case 6: return 66;
            case 7: return 77;
            case 8: return 88;
            case 9: return 99;
            case 10: return 110;
            case 11: return 111;
            case 12: return 112;
            case 13: return 113;
            case 14: return 114;
            case 15: return 115;
            case 16: return 116;
            default: return -1;
        }
    }

    private static int sparseSwitch(int value) {
        switch (value) {
            case -1000: return 1;
            case -37: return 2;
            case 1: return 3;
            case 7: return 4;
            case 50: return 5;
            case 100: return 6;
            case 250: return 7;
            case 500: return 8;
            case 2024: return 9;
            case 9999: return 10;
            default: return -2;
        }
    }

    private static int throwFlow(int value) {
        if (value < 0) {
            throw new IllegalArgumentException("negative");
        }
        return value + 7;
    }

    private static int multiCatch(String text, int index) {
        int[] values = new int[] {5, 6};
        try {
            return Integer.parseInt(text) + values[index];
        } catch (NumberFormatException error) {
            return -101;
        } catch (ArrayIndexOutOfBoundsException error) {
            return -102;
        } catch (RuntimeException error) {
            return -103;
        }
    }

    private static int tryFinally(int value) {
        int result = 0;
        try {
            if (value > 0) {
                result = value * 3;
            } else {
                throw new IllegalArgumentException("non-positive");
            }
        } catch (IllegalArgumentException error) {
            result = -value;
        } finally {
            result += 1;
        }
        return result;
    }

    private static int loopFlow(int value) {
        int total = 0;
        for (int i = 0; i < value; i++) {
            switch (i & 3) {
                case 0: total += i; break;
                case 1: total -= i; break;
                case 2: total += i * 2; break;
                default: total -= i * 2; break;
            }
        }
        return total;
    }

    private static int bigLocalFlow(int seed) {
        int a0 = seed + 1;
        int a1 = seed + 2;
        int a2 = seed + 3;
        int a3 = seed + 4;
        int a4 = seed + 5;
        int a5 = seed + 6;
        int a6 = seed + 7;
        int a7 = seed + 8;
        int a8 = seed + 9;
        int a9 = seed + 10;
        int a10 = seed + 11;
        int a11 = seed + 12;
        int a12 = seed + 13;
        int a13 = seed + 14;
        int a14 = seed + 15;
        int a15 = seed + 16;
        int total = 0;
        if ((a0 & 1) == 0) total += a0; else total -= a0;
        if ((a1 & 1) == 0) total += a1; else total -= a1;
        if ((a2 & 1) == 0) total += a2; else total -= a2;
        if ((a3 & 1) == 0) total += a3; else total -= a3;
        if ((a4 & 1) == 0) total += a4; else total -= a4;
        if ((a5 & 1) == 0) total += a5; else total -= a5;
        if ((a6 & 1) == 0) total += a6; else total -= a6;
        if ((a7 & 1) == 0) total += a7; else total -= a7;
        if ((a8 & 1) == 0) total += a8; else total -= a8;
        if ((a9 & 1) == 0) total += a9; else total -= a9;
        if ((a10 & 1) == 0) total += a10; else total -= a10;
        if ((a11 & 1) == 0) total += a11; else total -= a11;
        if ((a12 & 1) == 0) total += a12; else total -= a12;
        if ((a13 & 1) == 0) total += a13; else total -= a13;
        if ((a14 & 1) == 0) total += a14; else total -= a14;
        if ((a15 & 1) == 0) total += a15; else total -= a15;
        return total + a15;
    }

    private static void log(String label, long value) {
        Log.i(TAG, label + "=" + value);
    }

    private static void log(String label, String value) {
        Log.i(TAG, label + "=" + value);
    }

    public static void run() {
        try {
            log("intFlow+", intFlow(5));
            log("intFlow-", intFlow(-4));
            log("floatMix", floatMix(3, 1.25f));
            log("wideMix", wideMix(4, 1234567890123L, 2.5));
            log("charShort", charShortFlow((byte) -5, 'A', (short) 12));
            log("referenceBox", referenceFlow(new Box(4), new int[] {7, 8}));
            log("referenceString", referenceFlow("abc", new int[] {1}));
            log("arrayFlow", arrayFlow(3, 5));
            log("filledArray", filledArray(2, 3));
            log("invokeFlow", invokeFlow(12L, 3.5, "stress", new int[] {2, 4}));
            log("packedSwitch", packedSwitch(16));
            log("packedDefault", packedSwitch(99));
            log("sparseSwitch", sparseSwitch(2024));
            log("sparseDefault", sparseSwitch(3));
            log("throwFlow", throwFlow(4));
            try {
                throwFlow(-1);
                log("throwCatch", "unexpected");
            } catch (IllegalArgumentException error) {
                log("throwCatch", error.getClass().getSimpleName());
            }
            log("multiCatchOk", multiCatch("12", 0));
            log("multiCatchNumber", multiCatch("x", 0));
            log("multiCatchIndex", multiCatch("1", 5));
            log("tryFinally+", tryFinally(5));
            log("tryFinally-", tryFinally(-4));
            log("loopFlow", loopFlow(9));
            log("bigLocalFlow", bigLocalFlow(3));
            log("run", "ok");
        } catch (Throwable error) {
            Log.e(TAG, "run=error:" + error.getClass().getName(), error);
        }
    }
}
