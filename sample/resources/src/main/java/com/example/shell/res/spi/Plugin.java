package com.example.shell.res.spi;

/** ServiceLoader 的接口：实现类在 META-INF/services 里按**名字**注册。 */
public interface Plugin {

    String marker();
}
