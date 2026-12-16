package io.github.amsonix.molt

import org.gradle.testfixtures.ProjectBuilder
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MoltDexFlattenDslTest {
    @Test
    fun flattenDslIsOptIn() {
        val project = ProjectBuilder.builder().build()
        val extension = project.objects.newInstance(DexControlFlowExtension::class.java)

        // Default is off.
        assertFalse(
            MoltObfuscateVariantWiring.resolveControlFlowFlattenEnabled(project, extension).get(),
        )

        // DSL can opt in.
        extension.flatten.set(true)
        assertTrue(
            MoltObfuscateVariantWiring.resolveControlFlowFlattenEnabled(project, extension).get(),
        )

        // Internal property remains the explicit CI override; the real-build path is
        // covered by the sample build with -Pmolt.dexControlFlow.flatten and -PflattenDsl.
    }
}
