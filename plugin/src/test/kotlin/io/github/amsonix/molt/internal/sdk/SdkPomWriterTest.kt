package io.github.amsonix.molt.internal.sdk

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SdkPomWriterTest {

    @Test
    fun writesCoordinatesAndDependencies() {
        val pom = SdkPomWriter.write(
            groupId = "com.acme",
            artifactId = "sdk",
            version = "1.2.3",
            dependencies = listOf("androidx.core:core:1.12.0"),
        )
        assertTrue(pom.contains("<groupId>com.acme</groupId>"))
        assertTrue(pom.contains("<artifactId>sdk</artifactId>"))
        assertTrue(pom.contains("<version>1.2.3</version>"))
        assertTrue(pom.contains("<packaging>aar</packaging>"))
        assertTrue(pom.contains("<artifactId>core</artifactId>"))
        assertTrue(pom.contains("<version>1.12.0</version>"))
    }

    @Test
    fun omitsDependencyBlockWhenEverythingIsEmbedded() {
        val pom = SdkPomWriter.write("com.acme", "sdk", "1.0.0", emptyList())
        assertFalse("整包把依赖都内联了，不应出现 dependencies 段", pom.contains("<dependencies>"))
    }

    @Test
    fun skipsMalformedCoordinates() {
        val pom = SdkPomWriter.write("com.acme", "sdk", "1.0.0", listOf("broken", "a:b:1.0"))
        assertTrue(pom.contains("<artifactId>b</artifactId>"))
        assertFalse(pom.contains("broken"))
    }
}
