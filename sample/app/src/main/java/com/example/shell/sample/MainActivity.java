package com.example.shell.sample;

import android.app.Activity;
import android.os.Bundle;
import android.util.Log;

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

        // ASM CFF 探针：运行期结果必须与未平坦化一致
        android.util.Log.i(TAG, "cff=" + CffProbe.compute((int) (System.nanoTime() & 7)));
        android.util.Log.i(TAG, "cffsum=" + CffProbe.sum((int) (System.nanoTime() & 7) + 1));
        android.util.Log.i(TAG, "flt=" + CffProbe.fltProbe((int) (System.nanoTime() & 0xFF)));
        android.util.Log.i(TAG, "secret=" + CffProbe.readSecret().length());
        android.util.Log.i(TAG, "cffmath=" + CffMath.clamp((int) (System.nanoTime() & 15) - 8, -5, 5)
                + ":" + CffMath.sign((int) (System.nanoTime() & 7) - 3));
        long cffStart = System.nanoTime();
        int cffAcc = 0;
        for (int i = 0; i < 1_000_000; i++) {
            cffAcc += CffProbe.compute((i & 7) + 1);
            cffAcc += CffMath.clamp((i & 15) - 8, -5, 5);
        }
        long cffMs = (System.nanoTime() - cffStart) / 1_000_000L;
        android.util.Log.i(TAG, "cffbench=" + cffMs + "ms acc=" + cffAcc);
        android.util.Log.i(TAG, "cfftext=" + CffText.upper("Molt") + ":" + CffText.lower("CFF"));
        // 1.5.0 F3 代码形态夹具：lambda / 注解 / native 声明 / 匿名内部类 / 接口实现
        android.util.Log.i(TAG, ShapeFixture.probe());
        long sumStart = System.nanoTime();
        int sumAcc = 0;
        for (int i = 0; i < 200_000; i++) {
            sumAcc += CffProbe.sum((i & 7) + 1);
        }
        long sumMs = (System.nanoTime() - sumStart) / 1_000_000L;
        android.util.Log.i(TAG, "cffsums=" + sumMs + "ms acc=" + sumAcc);
        android.util.Log.i(TAG, "cffguarddiv=" + CffProbe.guardedDiv(2) + ":" + CffProbe.guardedDiv(0));
        android.util.Log.i(TAG, "cffguard=" + CffProbe.guarded(0, "a", 7) + ":" + CffProbe.guarded(1, "a", 7) + ":" + CffProbe.guarded(1, "a", null));
        // 单次解密成本基准：ChaCha20 改造后必须知道每次 d() 的代价（docs/releases/1.6.0.zh-CN.md 的 P0-4）。
        // 循环调用一个含加密常量的方法：每次 = LDC(密文) + d() 解密。
        long fogStart = System.nanoTime();
        int fogAcc = 0;
        for (int i = 0; i < 20000; i++) {
            fogAcc += fogBench().length();
        }
        long fogNs = System.nanoTime() - fogStart;
        android.util.Log.i(TAG, "fogbench=" + (fogNs / 20000) + "ns acc=" + fogAcc);

        // 1.6 per-site key 夹具：pattern 命中的同一明文在三处以不同 key 加密，运行时都必须解回。
        android.util.Log.i(TAG, "perseite=" + (PerSiteFixture.ok() ? "ok" : "bad"));

        // flatten 语义夹具（被 keep 住，R8 不会内联掉 → 必然被 dex 层平坦化）。
        int fl1 = FlattenProbe.sum(5);
        int fl2 = FlattenProbe.classify(7);
        int fl3 = FlattenProbe.classify(-3);
        int fl4 = FlattenProbe.classify(0);
        int fl5 = FlattenProbe.tryCatch("41");
        int fl6 = FlattenProbe.tryCatch("not-a-number");
        Object monitorLock = new Object();
        int fl7 = FlattenProbe.monitorCatch(monitorLock, "41");
        int fl8 = FlattenProbe.monitorCatch(monitorLock, "not-a-number");
        boolean fl9 = Thread.holdsLock(monitorLock);
        int sw1 = FlattenProbe.switchProbe(1);
        int sw2 = FlattenProbe.switchProbe(2);
        int sw3 = FlattenProbe.switchProbe(3);
        int sw4 = FlattenProbe.switchProbe(4);
        int sw7 = FlattenProbe.switchProbe(7);
        int sw9 = FlattenProbe.switchProbe(9);
        int swd = FlattenProbe.switchProbe(999);
        int swn = FlattenProbe.switchProbe(-2);
        int fi0 = FlattenProbe.fillProbe(0);
        int fi15 = FlattenProbe.fillProbe(15);
        int fin = FlattenProbe.fillProbe(-1);
        int so1 = FlattenProbe.switchOnlyProbe(1);
        int so16 = FlattenProbe.switchOnlyProbe(16);
        int sod = FlattenProbe.switchOnlyProbe(999);
        // DEX flatten method-level benchmark: same kept methods, compare default build
        // with the -PflattenDsl build. Keep the result live through the log line.
        long flatStart = System.nanoTime();
        int flatAcc = 0;
        for (int i = 0; i < 1_000_000; i++) {
            flatAcc += FlattenProbe.sum(6);
            flatAcc += FlattenProbe.classify((i & 15) - 8);
        }
        long flatMs = (System.nanoTime() - flatStart) / 1_000_000L;
        android.util.Log.i(TAG, "flatbench=" + flatMs + "ms acc=" + flatAcc);

        android.util.Log.i(TAG, "flatprobe=" + (fl1 == 2 && fl2 == 1 && fl3 == -1 && fl4 == 0
                && fl5 == 41 && fl6 == -7 && fl7 == 41 && fl8 == -9 && !fl9
                && sw1 == 11 && sw2 == 22 && sw3 == 33 && sw4 == 44
                && sw7 == 77 && sw9 == 99 && swd == -1 && swn == 22
                && fi0 == 2 && fi15 == 53 && fin == -1
                && so1 == 11 && so16 == 116 && sod == -1
                ? "ok" : "bad:" + fl1 + "," + fl2 + "," + fl3 + "," + fl4 + "," + fl5 + "," + fl6
                        + "," + fl7 + "," + fl8 + ",holdsLock=" + fl9
                        + ",switch=" + sw1 + "," + sw2 + "," + sw3 + "," + sw4 + ","
                        + sw7 + "," + sw9 + "," + swd + ",neg=" + swn
                        + ",fill=" + fi0 + "," + fi15 + "," + fin
                        + ",switchOnly=" + so1 + "," + so16 + "," + sod));

        // flatten 语义等价性：固定输入 → 固定期望（CffProbe 这几个方法会被 dex 层平坦化）。
        int f1 = CffProbe.compute(3);      // 2*3 = 6
        int f2 = CffProbe.compute(-2);     // -(-2) = 2
        int f3 = CffProbe.sum(5);          // 0-1+2-3+4 = 2
        android.util.Log.i(TAG, "flatsem=" + (f1 == 6 && f2 == 2 && f3 == 2
                ? "ok" : "bad:" + f1 + "," + f2 + "," + f3));

        // 运行时按名查找：资源名被混淆改写后 getIdentifier 会返回 0（1.5.0 真实工程就是这样崩的）。
        // 扫描器应把这些常量名保留原名；这里探针断言 id != 0。
        int lookupId = getResources().getIdentifier("app_name", "string", getPackageName());
        android.util.Log.i(TAG, "lookup=" + (lookupId != 0 ? "ok" : "zero"));
        // 全限定名形态：getIdentifier 支持 package:type/name；扫描器必须也保留该资源名。
        int fullLookupId = getResources().getIdentifier(
                "com.example.shell.sample:raw/molt_raw_probe", null, null);
        android.util.Log.i(TAG, "lookupfull=" + (fullLookupId != 0 ? "ok" : "zero"));

        // ConstantValue 通道真机探针：字段初值被加密 + <clinit> 还原，反射读必须是明文。
        // 直接写 ConstantProbe.VALUE 会被 javac 内联成 LDC，测到的是另一条通道。
        try {
            String constantValue = ConstantProbe.read();
            android.util.Log.i(TAG, "const=" + ("constant-field-value-24680".equals(constantValue)
                    ? "ok:" + constantValue
                    : "bad:" + constantValue));
        } catch (Throwable t) {
            android.util.Log.i(TAG, "const=error:" + t);
        }

        // 字符串加密标记（历史断言：明文不应出现在 APK 里）
        String marker = "molt string fog marker";
        System.out.println(marker);

        // 反射 + ServiceLoader：实现见 resources 模块的 ProbeRuntime（与 probe 夹具共用）
        StressProbe.run();
        com.example.shell.res.ProbeRuntime.run(TAG);
        // res/raw 加密验收：这份文件在 APK 里应是密文（MAGIC + KEY + XOR），
        // 必须经 RawAssets 还原后才能读出明文。
        try {
            String text = readRawString(getResources().openRawResource(R.raw.molt_raw_probe));
            android.util.Log.i(TAG, "raw=" + (text.contains("raw-probe-ok") ? "ok" : "bad") + ":" + text);
        } catch (Throwable error) {
            android.util.Log.i(TAG, "raw=error:" + error.getClass().getSimpleName());
        }
        // 两参形态：TypedValue 由 framework 自己填充，返回流仍必须是解密后的内容。
        try {
            android.util.TypedValue value = new android.util.TypedValue();
            String text = readRawString(
                    getResources().openRawResource(R.raw.molt_raw_probe, value));
            android.util.Log.i(TAG, "rawtyped=" + (text.contains("raw-probe-ok") ? "ok" : "bad")
                    + ":type=" + value.type + ":" + text);
        } catch (Throwable error) {
            android.util.Log.i(TAG, "rawtyped=error:" + error.getClass().getSimpleName());
        }
    }

    private static String readRawString(java.io.InputStream in) throws java.io.IOException {
        java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
        byte[] tmp = new byte[256];
        int n;
        while ((n = in.read(tmp)) > 0) {
            buf.write(tmp, 0, n);
        }
        in.close();
        return buf.toString("UTF-8").trim();
    }

    /** 基准用：返回一个会被加密的字符串常量。 */
    private static String fogBench() {
        return "molt acceptance bench constant";
    }
}
