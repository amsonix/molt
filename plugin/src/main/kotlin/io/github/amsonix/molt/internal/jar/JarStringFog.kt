package io.github.amsonix.molt.internal.jar

import javax.tools.ToolProvider
import java.io.File

/**
 * JAR 通道的字符串解密 helper。
 *
 * 复用 DexStringEncryptor 的自包含密文格式：前 4 个 char 是每明文 key，
 * 之后是 XOR 密文；d() 解密逻辑与 buildFogSource 生成的 Java 逐字一致，
 * 但包名固定为 molt.jvm，不依赖 AGP/applicationId。
 */
internal object JarStringFog {

    const val CLASS_NAME = "molt.jvm.StringFog"
    const val DESCRIPTOR = "Lmolt/jvm/StringFog;"

    private val source = """
        package molt.jvm;

        public final class StringFog {
            private StringFog() {}

            public static String d(String s) {
                if (s == null) return null;
                char[] chars = s.toCharArray();
                if (chars.length < 4) return s;
                int k0 = chars[0] & 0xFF;
                int k1 = chars[1] & 0xFF;
                int k2 = chars[2] & 0xFF;
                int k3 = chars[3] & 0xFF;
                int salt = (chars.length - 4) & 0xFF;
                for (int i = 4; i < chars.length; i++) {
                    int plainIndex = i - 4;
                    int key = plainIndex % 4 == 0 ? k0 : plainIndex % 4 == 1 ? k1 : plainIndex % 4 == 2 ? k2 : k3;
                    chars[i] ^= (char) (key ^ salt ^ (plainIndex & 0xFF));
                }
                return new String(chars, 4, chars.length - 4);
            }
        }
    """.trimIndent()

    /** 用 JDK JavaCompiler 编译 helper 源码，返回 class 字节。null 表示当前 JVM 无编译器。 */
    fun compile(): ByteArray? {
        val compiler = ToolProvider.getSystemJavaCompiler() ?: return null
        val dir = createTempDir("molt-stringfog")
        try {
            val src = File(dir, "StringFog.java")
            src.writeText(source)
            val rc = compiler.run(null, null, null, "-d", dir.absolutePath, src.absolutePath)
            if (rc != 0) return null
            return File(dir, "molt/jvm/StringFog.class").readBytes()
        } finally {
            dir.deleteRecursively()
        }
    }
}
