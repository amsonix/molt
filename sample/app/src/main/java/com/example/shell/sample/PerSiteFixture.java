package com.example.shell.sample;

/**
 * 1.6 per-site key 夹具：同一明文在多个站点（方法被 keep，避免 R8 内联/去重掉站点）。
 * sample 的 stringEncrypt.perSitePatterns 匹配 "per-site-probe"。
 */
public final class PerSiteFixture {
    private PerSiteFixture() {
    }

    public static String first() {
        return "per-site-probe-value";
    }

    public static String second() {
        return "per-site-probe-value";
    }

    public static boolean ok() {
        return "per-site-probe-value".equals(first()) && first().equals(second());
    }
}
