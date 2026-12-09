package io.github.amsonix.molt.internal.bundle

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** 验证 method_ids 贴顶时的字符串加密保守降级判据（竞品同款）。 */
class DexMethodLimitGuardTest {

    private fun fakeDex(methodIds: Int): ByteArray {
        val b = ByteArray(0x5C)
        b[0] = 'd'.toByte(); b[1] = 'e'.toByte(); b[2] = 'x'.toByte(); b[3] = '\n'.toByte()
        ByteBuffer.wrap(b, 0x58, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(methodIds)
        return b
    }

    @Test
    fun atLimitIsSkipped() {
        assertTrue(DexBinaryPatchWriter.methodIdsAtLimit(fakeDex(65535)))
        assertTrue(DexBinaryPatchWriter.methodIdsAtLimit(fakeDex(65536)))
    }

    @Test
    fun belowLimitIsEncrypted() {
        assertFalse(DexBinaryPatchWriter.methodIdsAtLimit(fakeDex(65534)))
        assertFalse(DexBinaryPatchWriter.methodIdsAtLimit(fakeDex(1000)))
    }

    @Test
    fun malformedOrNullDoesNotCrash() {
        assertFalse(DexBinaryPatchWriter.methodIdsAtLimit(null))
        assertFalse(DexBinaryPatchWriter.methodIdsAtLimit(ByteArray(10)))
    }
}
