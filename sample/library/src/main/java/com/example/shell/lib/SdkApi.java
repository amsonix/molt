package com.example.shell.lib;

/** 普通公开 API 类：既不是 manifest 组件，也不出现在 layout 里。 */
public final class SdkApi {
    private SdkApi() {}

    public static String greeting() {
        return "hello";
    }
}
