package com.example.shell.res;

import android.util.Log;

import java.util.Iterator;
import java.util.ServiceLoader;

import com.example.shell.res.spi.Plugin;

/**
 * 反射与 ServiceLoader 入口的**共用实现**。
 *
 * 同时被两个执行路径调用，保证"验收素材只有一份"：
 *   - sample 的 app（scripts/runtime-acceptance.sh --app 在真机上跑）
 *   - feature probe 的临时工程（F19/F20，跨 AGP 版本跑）
 *
 * 两条路径都只按**名字**访问（Class.forName / ServiceLoader），
 * 所以它验证的正是 keep 规则要保证的那条契约。
 */
public final class ProbeRuntime {

    private ProbeRuntime() {
    }

    public static void run(String tag) {
        reflect(tag);
        serviceLoader(tag);
    }

    private static void reflect(String tag) {
        try {
            Class<?> entry = Class.forName("com.example.shell.res.ReflectiveEntry");
            Object value = entry.getMethod("marker").invoke(null);
            Log.i(tag, "reflect=ok:" + value);
        } catch (Throwable error) {
            Log.e(tag, "reflect=FAILED", error);
        }
    }

    private static void serviceLoader(String tag) {
        try {
            StringBuilder found = new StringBuilder();
            ServiceLoader<Plugin> loader = ServiceLoader.load(Plugin.class);
            for (Plugin plugin : loader) {
                if (found.length() > 0) {
                    found.append(',');
                }
                found.append(plugin.marker());
            }
            if (found.length() == 0) {
                Log.e(tag, "spi=FAILED:no-provider");
            } else {
                Log.i(tag, "spi=ok:" + found);
            }
        } catch (Throwable error) {
            Log.e(tag, "spi=FAILED", error);
        }
    }
}
