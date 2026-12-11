package io.github.amsonix.molt.internal.jar
import io.github.amsonix.molt.internal.transform.StringEncryptor


import javax.tools.ToolProvider
import java.io.File
import kotlin.io.path.createTempDirectory

/**
 * JAR 通道的字符串解密 helper。
 *
 * 复用 StringEncryptor 的密文格式：前 4 个 char 是 nonce（去重标识），之后是密文；
 * 真正的密钥落在本类的 K 数组里（与 app 通道的 Fog 类同构）。d() 解密逻辑与
 * buildFogSource 生成的 Java 逐字一致，但包名固定为 molt.jvm，不依赖 AGP/applicationId。
 */
internal object JarStringFog {

    const val CLASS_NAME = "molt.jvm.StringFog"
    const val DESCRIPTOR = "Lmolt/jvm/StringFog;"

    // d() 方法体复用 StringEncryption 的唯一真相源，避免与 encrypt() 密文格式漂移。
    // K 数组由传入的 key 生成——**必须**与 JarClassObfuscator 加密时用的同一个 key。
    private fun source(key: IntArray, seed: Int, variants: Int): String = """
        package molt.jvm;

        public final class StringFog {
            private StringFog() {}

${io.github.amsonix.molt.internal.transform.StringEncryptor.fogDecryptMethodSource(key, seed, variants)}
        }
    """.trimIndent()

    /** 用 JDK JavaCompiler 编译 helper 源码，返回 class 字节。null 表示当前 JVM 无编译器。 */
    fun compile(key: IntArray, seed: Int, variants: Int): ByteArray? {
        val compiler = ToolProvider.getSystemJavaCompiler() ?: return null
        val dir = createTempDirectory("molt-stringfog").toFile()
        try {
            val src = File(dir, "StringFog.java")
            src.writeText(source(key, seed, variants))
            val rc = compiler.run(null, null, null, "-d", dir.absolutePath, src.absolutePath)
            if (rc != 0) return null
            return File(dir, "molt/jvm/StringFog.class").readBytes()
        } finally {
            dir.deleteRecursively()
        }
    }
}
