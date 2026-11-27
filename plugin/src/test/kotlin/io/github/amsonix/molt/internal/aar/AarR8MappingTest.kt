package io.github.amsonix.molt.internal.aar

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.nio.file.Files

class AarR8MappingTest {

    private fun mapping(text: String): Map<String, String> {
        val file = Files.createTempFile("r8-mapping", ".txt").toFile()
        file.writeText(text.trimIndent(), Charsets.UTF_8)
        return AarR8Mapping.parse(file)
    }

    @Test
    fun parsesClassLinesAndSkipsMembers() {
        val parsed = mapping(
            """
            # compiler: R8
            com.example.Foo -> com.example.__molt.a:
                int field -> a
                1:1:void run():2:2 -> b
            com.example.Bar -> com.example.__molt.b:
            com.example.Kept -> com.example.Kept:
            """,
        )
        assertEquals(
            mapOf(
                "com.example.Foo" to "com.example.__molt.a",
                "com.example.Bar" to "com.example.__molt.b",
                "com.example.Kept" to "com.example.Kept",
            ),
            parsed,
        )
    }

    @Test
    fun missingFileYieldsEmptyMap() {
        assertEquals(emptyMap<String, String>(), AarR8Mapping.parse(File("/nonexistent/r8-mapping.txt")))
    }
}
