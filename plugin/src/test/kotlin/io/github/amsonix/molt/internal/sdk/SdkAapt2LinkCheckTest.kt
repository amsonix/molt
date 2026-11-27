package io.github.amsonix.molt.internal.sdk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SdkAapt2LinkCheckTest {

    @Test
    fun parseErrorsKeepsOnlyErrorLines() {
        val output = """
            warn: string/foo has no default translation.
            /tmp/res/layout/a.xml:2: error: resource color/x not found.
            note: compiling resources
            error: failed linking file resources.
        """.trimIndent()
        val errors = SdkAapt2LinkCheck.parseErrors(output)
        assertEquals(2, errors.size)
        assertTrue(errors[0].contains("color/x not found"))
        assertTrue(errors[1].contains("failed linking"))
    }

    @Test
    fun parseErrorsDeduplicatesAndTrims() {
        val output = """
              error: resource drawable/y not found.
            error: resource drawable/y not found.
        """.trimIndent()
        val errors = SdkAapt2LinkCheck.parseErrors(output)
        assertEquals(1, errors.size)
        assertEquals("error: resource drawable/y not found.", errors.single())
    }

    @Test
    fun parseErrorsIsCaseInsensitiveAndEmptyWhenClean() {
        assertEquals(emptyList<String>(), SdkAapt2LinkCheck.parseErrors("ok\n"))
        assertEquals(1, SdkAapt2LinkCheck.parseErrors("ERROR: boom").size)
    }
}
