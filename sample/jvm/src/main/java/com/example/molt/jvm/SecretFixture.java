package com.example.molt.jvm;

/** JAR 通道回归夹具：字符串应被加密，方法应被 CFF 平坦化。 */
public final class SecretFixture {
    private SecretFixture() {}

    /** 1.6 per-site 夹具：同一明文在另一个站点（pattern 命中后两处密文必须不同）。 */
    public static String greetingAgain() {
        return "hello-molt-jar-channel-secret";
    }

    public static String greeting() {
        int v = 7;
        String secret = "hello-molt-jar-channel-secret";
        if (v > 0) {
            return secret + ":positive";
        }
        return secret + ":other";
    }

    /**
     * ConstantValue 通道夹具：字段初值被加密 + `<clinit>` 还原。
     *
     * 直接写 `SecretFixture.CONSTANT_SECRET` 会被 javac 内联成 LDC（测到的是另一条通道），
     * 所以用反射按"类型 + static"取——顺带绕开改名后的字段名差异。
     */
    public static final String CONSTANT_SECRET = "constant-secret-jar-13579";

    public static String constantSecret() {
        for (java.lang.reflect.Field field : SecretFixture.class.getDeclaredFields()) {
            if (field.getType() == String.class
                    && java.lang.reflect.Modifier.isStatic(field.getModifiers())) {
                try {
                    field.setAccessible(true);
                    return (String) field.get(null);
                } catch (Exception e) {
                    return "ERR:" + e;
                }
            }
        }
        return null;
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
