package com.example.shell.sample;

/** ASM CFF 探针：无 try/catch 的小方法，便于观察平坦化是否进入产物。 */
public final class CffProbe {
    private CffProbe() {
    }

    public static int compute(int value) {
        if (value > 0) {
            return value * 2;
        }
        return -value;
    }

    /** 带循环 + 条件，验证多块平坦化。 */
    public static int sum(int count) {
        int total = 0;
        for (int i = 0; i < count; i++) {
            if ((i & 1) == 0) {
                total += i;
            } else {
                total -= i;
            }
        }
        return total;
    }
}
