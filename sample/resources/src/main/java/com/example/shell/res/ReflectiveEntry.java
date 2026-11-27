package com.example.shell.res;

/**
 * 只能靠反射拿到的入口：全类名在 keep 规则里，运行时 Class.forName 才能找到。
 * 混淆把它改名/删掉时，app 侧只会在运行时报 ClassNotFoundException。
 */
public final class ReflectiveEntry {

    private ReflectiveEntry() {
    }

    public static String marker() {
        return "reflective-entry-ok";
    }
}
