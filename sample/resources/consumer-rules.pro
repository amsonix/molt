# 反射 / ServiceLoader 入口：消费方与整包自己的 R8 都不能删
-keep class com.example.shell.res.shell.fogassets.** { *; }
-keep class com.example.shell.res.ReflectiveEntry { *; }
