package com.example.molt.jvm;

/** 真 JVM 运行入口：加密后的 jar 直接用 java -cp 运行，输出应仍是原文明文。 */
public final class Main {
    public static void main(String[] args) {
        System.out.println(SecretFixture.greeting());
        // ConstantValue 通道：反射读 static final String，必须是明文
        System.out.println(SecretFixture.constantSecret());
    }
}
