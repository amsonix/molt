package com.example.shell.sample;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 1.6/P0-1 门禁夹具（仅 -PleakProbe 编入）：类在加密选择集内，但运行时注解值不经过
 * LDC / ConstantValue / invokedynamic 通道，仍是与 per-site 加密串同值的明文。
 * 这模拟"加密后仍留在选择集类里的源残留"，让 gate 找到它并在 fail 下变红。
 */
@LeakProbe.Marker("per-site-probe-value")
public final class LeakProbe {
    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.TYPE)
    public @interface Marker {
        String value();
    }

    private LeakProbe() {
    }

    public static String leaky() {
        Marker marker = LeakProbe.class.getAnnotation(Marker.class);
        return marker == null ? "per-site-probe-value" : marker.value();
    }
}
