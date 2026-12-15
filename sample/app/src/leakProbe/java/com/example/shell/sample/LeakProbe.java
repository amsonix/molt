package com.example.shell.sample;

/** 1.6 门禁夹具（-PleakProbe 才编入）：故意保留与已加密字符串同值的明文，让 gate 找到残留。 */
public final class LeakProbe {
    private LeakProbe() {
    }

    public static String leaky() {
        return "per-site-probe-value";
    }
}
