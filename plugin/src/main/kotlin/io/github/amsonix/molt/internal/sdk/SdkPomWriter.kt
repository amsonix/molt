package io.github.amsonix.molt.internal.sdk

/**
 * 整包 POM 生成。
 *
 * embed 的工程依赖已经被合并进 AAR，**不能**出现在 `<dependencies>` 里——否则消费方会重复引入，
 * 甚至引到未混淆的那一份。这里只写未内联的外部模块依赖。
 */
internal object SdkPomWriter {

    fun write(
        groupId: String,
        artifactId: String,
        version: String,
        dependencies: List<String>,
    ): String = buildString {
        appendLine("<?xml version=\"1.0\" encoding=\"UTF-8\"?>")
        appendLine("<project xmlns=\"http://maven.apache.org/POM/4.0.0\">")
        appendLine("  <modelVersion>4.0.0</modelVersion>")
        appendLine("  <groupId>$groupId</groupId>")
        appendLine("  <artifactId>$artifactId</artifactId>")
        appendLine("  <version>$version</version>")
        appendLine("  <packaging>aar</packaging>")
        if (dependencies.isNotEmpty()) {
            appendLine("  <dependencies>")
            dependencies.forEach { coordinate ->
                val parts = coordinate.split(':')
                if (parts.size != 3) return@forEach
                appendLine("    <dependency>")
                appendLine("      <groupId>${parts[0]}</groupId>")
                appendLine("      <artifactId>${parts[1]}</artifactId>")
                appendLine("      <version>${parts[2]}</version>")
                appendLine("      <scope>compile</scope>")
                appendLine("    </dependency>")
            }
            appendLine("  </dependencies>")
        }
        appendLine("</project>")
    }
}
