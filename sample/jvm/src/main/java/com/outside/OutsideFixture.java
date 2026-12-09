package com.outside;

/** 包外类（不在 projectPackagePrefixes 内）：明文字符串应保持不变（验证加密范围）。 */
public final class OutsideFixture {
    private OutsideFixture() {}
    public static String value() {
        return "outside-fixture-plaintext-should-stay";
    }
}
