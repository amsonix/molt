# Sample release: keep R8 from stripping generated junk / library entry points.
-dontwarn com.example.shell.**

# 反射入口：全类名写在 Class.forName 里，被改名就找不到。
-keep class com.example.shell.res.ReflectiveEntry { public static *; }
# ServiceLoader：实现类名写在 META-INF/services 里，必须保名。
-keep class com.example.shell.res.spi.PluginImpl { public <init>(); }
-keep interface com.example.shell.res.spi.Plugin { *; }

# 让 release 崩溃堆栈能还原到源码行（AGP 默认配置不含这两项）。
-keepattributes SourceFile,LineNumberTable,RuntimeVisibleAnnotations

# 归因探针：保住无调用点的 static final String，让它只能靠 static_values 通道处理。
-keep,allowobfuscation class com.example.shell.sample.CffProbe {
    public static final java.lang.String ORPHAN_CONSTANT;
}

# 真机探针：字段只在反射里被读，R8 看不到引用会直接删掉；名字允许混淆，
# 探针按"类型 + static"找字段，不依赖名字。
-keep,allowobfuscation class com.example.shell.sample.ConstantProbe {
    public static final java.lang.String VALUE;
    public static java.lang.String read();
}

# flatten 语义夹具：必须活到 dex 层（否则 R8 内联后就无从平坦化）。
-keep class com.example.shell.sample.FlattenProbe {
    public static int sum(int);
    public static int classify(int);
    public static int tryCatch(java.lang.String);
    public static int monitorCatch(java.lang.Object, java.lang.String);
    public static int switchProbe(int);
    public static int fillProbe(int);
    public static int switchOnlyProbe(int);
}

# per-site key 夹具：方法必须活到字符串加密阶段（否则两处相同明文被 R8 合并，测不到 per-site）。
-keep class com.example.shell.sample.PerSiteFixture {
    public static java.lang.String first();
    public static java.lang.String second();
    public static boolean ok();
}

# 1.6 门禁夹具：只由 -PleakProbe 编入；保活才能让明文真的留在产物里。
-keep class com.example.shell.sample.LeakProbe { *; }

-keep class com.example.shell.sample.StressProbe { *; }
-keep class com.example.shell.sample.StressProbe$* { *; }
