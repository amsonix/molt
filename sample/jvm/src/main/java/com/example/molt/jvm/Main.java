package com.example.molt.jvm;

/** 真 JVM 运行入口：加密后的 jar 直接用 java -cp 运行，输出应仍是原文明文。 */
public final class Main {
    public static void main(String[] args) {
        System.out.println(SecretFixture.greeting());
    }
}
