package com.example.shell.res.spi;

/** 注册在 META-INF/services 里；名字被改就 ServiceLoader 找不到。 */
public final class PluginImpl implements Plugin {

    @Override
    public String marker() {
        return "service-loader-ok";
    }
}
