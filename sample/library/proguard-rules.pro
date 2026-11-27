# 公开 API + 反射入口：自己的 R8 不能删/改名
-keep class com.example.shell.lib.** { public protected *; }
-keep class com.example.shell.lib.ReflectiveEntry { *; }
