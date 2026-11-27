package com.example.shell.sample;

import android.app.Activity;
import android.os.Bundle;
import android.util.Log;

import java.util.ServiceLoader;

import com.example.shell.res.spi.Plugin;

/**
 * 验收用宿主 Activity。
 *
 * 除了原有的字符串加密标记，这里还跑两条"只能靠 keep 规则活下来"的路径：
 *   1. 反射：Class.forName + getMethod（全类名是字面量，被改名就找不到）
 *   2. ServiceLoader：实现类按 META-INF/services 里的名字加载
 *
 * 两者的结果都打到 logcat 的 `molt-acceptance` 标签，供 scripts/runtime-acceptance.sh --app 断言。
 */
public class MainActivity extends Activity {

    private static final String TAG = "molt-acceptance";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        // 字符串加密标记（历史断言：明文不应出现在 APK 里）
        String marker = "molt string fog marker";
        System.out.println(marker);

        // 1) 反射入口
        try {
            Class<?> entry = Class.forName("com.example.shell.res.ReflectiveEntry");
            Object value = entry.getMethod("marker").invoke(null);
            Log.i(TAG, "reflect=ok:" + value);
        } catch (Throwable error) {
            Log.e(TAG, "reflect=FAILED", error);
        }

        // 2) ServiceLoader 入口
        try {
            StringBuilder found = new StringBuilder();
            for (Plugin plugin : ServiceLoader.load(Plugin.class)) {
                if (found.length() > 0) {
                    found.append(',');
                }
                found.append(plugin.marker());
            }
            if (found.length() == 0) {
                Log.e(TAG, "spi=FAILED:no-provider");
            } else {
                Log.i(TAG, "spi=ok:" + found);
            }
        } catch (Throwable error) {
            Log.e(TAG, "spi=FAILED", error);
        }
    }
}
