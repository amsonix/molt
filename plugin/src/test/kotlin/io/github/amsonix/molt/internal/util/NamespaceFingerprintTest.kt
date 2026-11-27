package io.github.amsonix.molt.internal.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NamespaceFingerprintTest {

    @Test
    fun isDeterministicAndTwoLowercaseLetters() {
        val a = ObfuscateNaming.namespaceFingerprint("com.example.sdk")
        val b = ObfuscateNaming.namespaceFingerprint("com.example.sdk")
        assertEquals(a, b)
        assertEquals(2, a.length)
        assertTrue("必须是合法资源名字符", a.all { it in 'a'..'z' })
    }

    @Test
    fun differsForDifferentNamespaces() {
        // 实测：com.example.shell.lib -> xm，com.example.other.sdk -> ms，com.acme.sdk -> mg
        assertNotEquals(
            ObfuscateNaming.namespaceFingerprint("com.example.shell.lib"),
            ObfuscateNaming.namespaceFingerprint("com.example.other.sdk"),
        )
    }

    @Test
    fun obfuscatedNamesStartWithFingerprint() {
        val prefix = ObfuscateNaming.namespaceFingerprint("com.acme.sdk")
        val name = ObfuscateNaming.nextResourceName(java.util.Random(7), prefix, 3..5)
        assertTrue("名字应以指纹开头：$name", name.startsWith(prefix))
    }
}
