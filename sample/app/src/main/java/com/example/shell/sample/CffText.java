package com.example.shell.sample;

/** 第三个 CFF 覆盖类：无循环的字符串工具。 */
public final class CffText {
    private CffText() {
    }

    public static String upper(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        return value.toUpperCase();
    }

    public static String lower(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        return value.toLowerCase();
    }
}
