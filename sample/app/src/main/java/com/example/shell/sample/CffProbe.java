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
    /**
     * FLT 探针：有 int 参数（符号值来源）、多个 const 锚点、无方法调用——
     * 正好命中 dexControlFlow 的 L1 插入条件。用来确认费马谓词是否真的插进去了。
     */
    public static int fltProbe(int x) {
        int mask = 0x5A5A;
        int a = x ^ mask;
        int b = a + 12345;
        int c = b * 3;
        int d = c ^ 0x1234;
        return d + (a & 0xFF);
    }

    /**
     * D4 探针：static final String 的 ConstantValue 存在于 static_values 里，
     * 不在指令流中，字符串加密的 const-string 扫描碰不到它。用来验证 A 方案是否生效。
     */
    public static final String SECRET_CONSTANT = "a static final secret 12345";

    public static String readSecret() {
        return SECRET_CONSTANT;
    }

    /**
     * 归因探针：**没有任何调用点**，靠 proguard 的 -keep 保住。
     *
     * 这样 R8 不会把它内联到调用点，明文只可能存在于 static_values 里——
     * 于是"dex 里还有没有这个明文"就能单独证明 ConstantValue 通道是否生效。
     */
    public static final String ORPHAN_CONSTANT = "orphan static value 98765";

    /** try/catch 探针：handler 入口栈深 1，必须仍可平坦化并能正确捕获异常。 */
    public static int guardedDiv(int x) {
        try {
            return 10 / x;
        } catch (ArithmeticException e) {
            return -1;
        }
    }

    /** try/catch 探针：异常边 + 引用合流，验证 CFF 在异常表存在时仍能安全平坦化。 */
    public static String guarded(int x, String a, Object b) {
        Object value;
        try {
            if (x == 0) {
                value = a;
            } else {
                value = b;
            }
            return value.toString();
        } catch (RuntimeException e) {
            return e.getMessage();
        }
    }

}
