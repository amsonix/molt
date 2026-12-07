package com.example.shell.sample;

import java.util.function.Function;
import java.util.function.Supplier;

/**
 * 代码形态夹具（1.5.0 F3）：覆盖改名/改写逻辑对"非平凡形态"的容错。
 *
 * 不引真 Compose/JNI 依赖（本机无网络），只用 JDK/Android 自带类型造出等价形态：
 *  - lambda / 匿名内部类 → 合成方法、invokedynamic、内部类引用
 *  - 自定义注解 → 运行时可见注解的类名
 *  - native 声明 → JNI 方法签名形态（不加载 so，只编译通过）
 *  - 嵌套类 / 接口 → 跨类型引用与 R8 短名交互
 *
 * 这些形态本身不参与业务，仅供 sample 构建与回归断言使用；
 * 若 molt 的改名/改写对这些形态处理不当，sample 构建或反射探针会失败。
 */
public final class ShapeFixture {

    /** 运行时可见注解：注解类型名与成员名都在改名范围内。 */
    @java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME)
    public @interface Marker {
        String value();
    }

    @Marker("shape-fixture")
    public static final class Annotated {
        public String label() {
            return "annotated";
        }
    }

    /** JNI 声明形态：只声明、不加载，验证改名不会破坏 native 方法签名解析。 */
    public static native int nativeProbe(int input);

    /** lambda 形态：捕获局部变量，产生合成方法。 */
    public static Function<Integer, Integer> lambdaAdder(final int delta) {
        return value -> value + delta;
    }

    /** 匿名内部类形态：产生 $1 类。 */
    public static Supplier<String> anonymousSupplier() {
        return new Supplier<String>() {
            @Override
            public String get() {
                return "anonymous";
            }
        };
    }

    /** 接口 + 实现：覆盖接口方法改名与实现类跟随。 */
    public interface Callback {
        void onEvent(String event);
    }

    public static final class CallbackImpl implements Callback {
        @Override
        public void onEvent(String event) {
            System.setProperty("molt.shape.fixture.last", event);
        }
    }

    /** 供回归脚本通过反射调用的入口，返回各形态是否可用。 */
    public static String probe() {
        Callback cb = new CallbackImpl();
        cb.onEvent("ok");
        boolean lambdaOk = lambdaAdder(2).apply(3) == 5;
        boolean anonOk = "anonymous".equals(anonymousSupplier().get());
        boolean annotatedOk = Annotated.class.isAnnotationPresent(Marker.class);
        boolean last = "ok".equals(System.getProperty("molt.shape.fixture.last"));
        return "shape=" + (lambdaOk && anonOk && annotatedOk && last);
    }
}
