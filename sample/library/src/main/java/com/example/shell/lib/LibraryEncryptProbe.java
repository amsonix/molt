package com.example.shell.lib;

/**
 * 1.6 AAR 通道夹具：LDC per-site、static final ConstantValue、普通 LDC 各一条。
 * 方法名必须保留（sample/library 的 keep 规则），回归用反射在 JVM 上验证解密结果。
 */
public final class LibraryEncryptProbe {
    private LibraryEncryptProbe() {
    }

    public static final String CONSTANT = "lib-constant-probe-24680";

    public static String first() {
        return "lib-per-site-probe-value";
    }

    public static String second() {
        return "lib-per-site-probe-value";
    }

    public static String plain() {
        return "lib-plain-probe-value";
    }
}
