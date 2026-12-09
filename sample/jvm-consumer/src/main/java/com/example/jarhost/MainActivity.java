package com.example.jarhost;

import android.app.Activity;
import android.os.Bundle;
import android.util.Log;

/** 真机验收入口：调用改名后的 Xf3.greeting()（字符串经 StringFog.d() 解密）。 */
public class MainActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        try {
            String s = com.example.molt.jvm.Xf3.greeting();
            Log.i("molt-jar-accept", "greeting=" + s);
        } catch (Throwable t) {
            Log.i("molt-jar-accept", "error=" + t);
        }
    }
}
