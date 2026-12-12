# Sample release: keep R8 from stripping generated junk / library entry points.
-dontwarn com.example.shell.**

# 反射入口：全类名写在 Class.forName 里，被改名就找不到。
-keep class com.example.shell.res.ReflectiveEntry { public static *; }
# ServiceLoader：实现类名写在 META-INF/services 里，必须保名。
-keep class com.example.shell.res.spi.PluginImpl { public <init>(); }
-keep interface com.example.shell.res.spi.Plugin { *; }

# 让 release 崩溃堆栈能还原到源码行（AGP 默认配置不含这两项）。
-keepattributes SourceFile,LineNumberTable
