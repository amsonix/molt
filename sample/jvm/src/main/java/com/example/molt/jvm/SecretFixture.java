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
}
