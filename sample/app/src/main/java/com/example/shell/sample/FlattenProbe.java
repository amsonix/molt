package com.example.shell.sample;

/**
 * dex 层平坦化的语义夹具。
 *
 * R8 会把 sample 里大部分业务方法内联掉，剩下的方法又普遍带 try/catch——
 * 那些都不会被平坦化，于是"平坦化=0"时设备验收其实什么都没验。这个类被 keep 住，
 * 且刻意只含 if / 循环，让平坦化必然命中。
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
}
