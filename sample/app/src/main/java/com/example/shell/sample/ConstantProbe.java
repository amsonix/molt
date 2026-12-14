package com.example.shell.sample;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;

/**
 * ConstantValue 通道的**真机**探针。
 *
 * `static final String` 的初值不在指令流里，而 javac 又会把源码里对它的引用直接内联成
 * LDC 常量——所以"在代码里读这个字段"测到的是 `const-string` 通道，不是字段初值通道。
 * 这里用反射按"类型 + static"找字段：既绕开内联，也不依赖字段名（release 里名字会被混淆）。
 *
 * 断言口径：`read()` 必须返回明文。返回密文说明 `<clinit>` 还原没生效；
 * 返回 null 说明字段被 R8 删了（keep 规则没保住）。
 */
public final class ConstantProbe {

    private ConstantProbe() {
    }

    public static final String VALUE = "constant-field-value-24680";

    /** 反射读第一个 static String 字段的值。 */
    public static String read() throws Exception {
        for (Field field : ConstantProbe.class.getDeclaredFields()) {
            if (field.getType() == String.class && Modifier.isStatic(field.getModifiers())) {
                field.setAccessible(true);
                return (String) field.get(null);
            }
        }
        return null;
    }
}
