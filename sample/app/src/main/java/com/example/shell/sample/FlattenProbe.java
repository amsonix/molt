package com.example.shell.sample;

/**
 * dex 层平坦化的语义夹具。
 *
 * R8 会把 sample 里大部分业务方法内联掉，剩下的方法又普遍带 try/catch/monitor——
 * 其中一部分不会平坦化，于是"平坦化=0"时设备验收其实什么都没验。这个类被 keep 住，
 * 且刻意只含 if / 循环 / 一个简单 try-catch / 一个同步块 try-catch，让平坦化必然命中。
 */
public final class FlattenProbe {

    private FlattenProbe() {
    }

    /** 带循环 + 条件：0-1+2-3+4 = 2（v=5）。 */
    public static int sum(int v) {
        int total = 0;
        for (int i = 0; i < v; i++) {
            if ((i & 1) == 0) {
                total += i;
            } else {
                total -= i;
            }
        }
        return total;
    }

    /** 三分支：>0 → 1，<0 → -1，0 → 0。 */
    public static int classify(int v) {
        if (v > 0) {
            return 1;
        }
        if (v < 0) {
            return -1;
        }
        return 0;
    }

    /** try/catch 异常路径：合法输入返回解析值，非法输入由 catch 返回 -7。 */
    public static int tryCatch(String text) {
        try {
            int value = Integer.parseInt(text);
            return value > 0 ? value : -value;
        } catch (NumberFormatException e) {
            return -7;
        }
    }

    /** 同步块 + try/catch：正常和异常返回都必须释放 monitor。 */
    public static int monitorCatch(Object lock, String text) {
        synchronized (lock) {
            try {
                return Integer.parseInt(text);
            } catch (NumberFormatException e) {
                return -9;
            }
        }
    }

    /** switch 的 case 目标直接落在 return 路径上，避免 R8 生成 goto 目标。 */
    public static int switchProbe(int value) {
        int selector = value;
        if (value < 0) {
            selector = -value;
        }
        switch (selector) {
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

    /** 只有 switch、没有其他分支；用于验证 switch-only 降级后进入正常 dispatcher。 */
    public static int switchOnlyProbe(int value) {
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

    /** 数组字面量应保留 fill-array-data；带一个 if 分支以便进入 flatten。 */
    public static int fillProbe(int index) {
        int[] values = {
            2, 3, 5, 7, 11, 13, 17, 19,
            23, 29, 31, 37, 41, 43, 47, 53
        };
        if (index < 0) {
            return -1;
        }
        return values[index & 15];
    }
}
