package com.example.molt.jvm;

/** JAR 通道回归夹具：字符串应被加密，方法应被 CFF 平坦化。 */
public final class SecretFixture {
    private SecretFixture() {}

    public static String greeting() {
        int v = 7;
        String secret = "hello-molt-jar-channel-secret";
        if (v > 0) {
            return secret + ":positive";
        }
        return secret + ":other";
    }

    /** 循环方法：skipLoops=true 时应被跳过（回归验证用）。 */
    public static int sumLoop(int n) {
        int total = 0;
        for (int i = 0; i < n; i++) {
            total += i;
        }
        return total;
    }
}
