package io.github.amsonix.molt.internal.util

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResourceObfuscateSettingsResolverTest {

    @Test
    fun resolve_usesGlobalWhenNoVariantOverride() {
        val resolved = ResourceObfuscateSettingsResolver.resolve(
            globalInjectXmlJunk = false,
            globalImageAntiDetect = true,
            globalImagePngMicroCompress = false,
            globalImageJpegMicroCompress = true,
            globalIncrementalOverlay = true,
        )
        assertTrue(resolved.imageAntiDetect)
        assertFalse(resolved.injectXmlJunk)
        assertTrue(resolved.imageAntiDetect)
    }

    @Test
    fun resolve_variantOverrideWinsOverGlobal() {
        val resolved = ResourceObfuscateSettingsResolver.resolve(
            globalInjectXmlJunk = true,
            globalImageAntiDetect = true,
            globalImagePngMicroCompress = true,
            globalImageJpegMicroCompress = true,
            globalIncrementalOverlay = true,
            variantImageAntiDetect = false,
            variantIncrementalOverlay = false,
        )
        assertTrue(resolved.injectXmlJunk)
        assertFalse(resolved.imageAntiDetect)
        assertFalse(resolved.incrementalOverlay)
    }
}
