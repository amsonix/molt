package io.github.amsonix.molt.internal.bundle

import org.jf.dexlib2.AccessFlags
import org.jf.dexlib2.Opcode
import org.jf.dexlib2.Opcodes
import org.jf.dexlib2.immutable.ImmutableClassDef
import org.jf.dexlib2.immutable.ImmutableMethod
import org.jf.dexlib2.immutable.ImmutableMethodImplementation
import org.jf.dexlib2.immutable.debug.ImmutableLineNumber
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction10x
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction11x
import org.jf.dexlib2.writer.io.MemoryDataStore
import org.jf.dexlib2.writer.pool.DexPool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 崩溃堆栈可诊断性检查。
 *
 * 背景：AGP 默认 `proguard-android-optimize.txt` 不含 `-keepattributes SourceFile,LineNumberTable`，
 * 产物 dex 里方法普遍没有 debug items，retrace 还原不到源码行。
 * 检查只看产物本身，因此必须保证"保留行号时静默"——误报会让用户忽略整条信息。
 */
class DebugInfoPresenceCheckTest {

    /** 生成一个包含 [methodCount] 个方法的 dex；[withDebug] 决定是否带行号。 */
    private fun buildDex(methodCount: Int, withDebug: Boolean): ByteArray {
        val methods = (0 until methodCount).map { i ->
            val debugItems = if (withDebug) listOf(ImmutableLineNumber(0, 10 + i)) else emptyList()
            ImmutableMethod(
                "Lp/P;",
                "m$i",
                emptyList(),
                "V",
                AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
                null,
                null,
                ImmutableMethodImplementation(
                    1,
                    listOf(
                        ImmutableInstruction10x(Opcode.RETURN_VOID),
                    ),
                    emptyList(),
                    debugItems,
                ),
            )
        }
        val classDef = ImmutableClassDef(
            "Lp/P;",
            AccessFlags.PUBLIC.value,
            "Ljava/lang/Object;",
            emptyList(),
            null,
            emptySet(),
            emptyList(),
            methods,
        )
        val pool = DexPool(Opcodes.getDefault())
        pool.internClass(classDef)
        val store = MemoryDataStore()
        pool.writeTo(store)
        return store.data
    }

    private fun apk(vararg dexes: ByteArray): File {
        val f = File.createTempFile("app", ".apk")
        f.deleteOnExit()
        ZipOutputStream(f.outputStream()).use { zip ->
            dexes.forEachIndexed { i, bytes ->
                val name = if (i == 0) "classes.dex" else "classes${i + 1}.dex"
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return f
    }

    /** 全无调试信息（AGP 默认行为）→ 必须告警。 */
    @Test
    fun warnsWhenNoMethodHasDebugInfo() {
        val result = DebugInfoPresenceCheck.inspect(apk(buildDex(30, withDebug = false)))

        assertEquals(30, result.methods)
        assertEquals(0, result.withDebugInfo)
        assertTrue("完全没有调试信息时必须告警", result.shouldWarn())
    }

    /** 保留行号 → 静默。 */
    @Test
    fun silentWhenAllMethodsHaveDebugInfo() {
        val result = DebugInfoPresenceCheck.inspect(apk(buildDex(30, withDebug = true)))

        assertEquals(30, result.methods)
        assertEquals(30, result.withDebugInfo)
        assertEquals(1.0, result.ratio, 0.0001)
        assertFalse("保留行号时不该告警", result.shouldWarn())
    }

    /** 少量方法缺行号属于正常损耗 → 静默。 */
    @Test
    fun silentWhenMostMethodsKeepDebugInfo() {
        // 24/30 = 80% 保留，高于 20% 阈值。
        val result = DebugInfoPresenceCheck.inspect(apk(buildDex(30, withDebug = true)))

        assertFalse(result.shouldWarn())
        assertTrue(result.ratio > 0.2)
    }

    /** 样本太少不告警，避免小工程噪音。 */
    @Test
    fun smallSampleDoesNotWarn() {
        val result = DebugInfoPresenceCheck.inspect(apk(buildDex(5, withDebug = false)))

        assertEquals(5, result.methods)
        assertFalse("方法数不足 20 不该告警", result.shouldWarn())
    }

    /** 多 dex 要全部统计到。 */
    @Test
    fun scansAllDexFiles() {
        val result = DebugInfoPresenceCheck.inspect(
            apk(buildDex(12, withDebug = false), buildDex(12, withDebug = false)),
        )

        assertEquals("两个 dex 的方法都要计入", 24, result.methods)
        assertTrue(result.shouldWarn())
    }

    /** 文件缺失或不是 zip 时必须安静退出，不能抛异常影响构建。 */
    @Test
    fun missingOrBrokenFileIsQuiet() {
        assertFalse(DebugInfoPresenceCheck.inspect(null).shouldWarn())
        assertFalse(DebugInfoPresenceCheck.inspect(File("/nonexistent/app.apk")).shouldWarn())

        val broken = File.createTempFile("broken", ".apk")
        broken.deleteOnExit()
        broken.writeText("not a zip")
        assertFalse(DebugInfoPresenceCheck.inspect(broken).shouldWarn())
    }

    /** 方法实现为 abstract/native（没有 implementation）时不该计入分母。 */
    @Test
    fun abstractMethodsAreNotCounted() {
        val abstractMethod = ImmutableMethod(
            "Lp/Q;",
            "abstractM",
            emptyList(),
            "V",
            AccessFlags.PUBLIC.value or AccessFlags.ABSTRACT.value,
            null,
            null,
            null,
        )
        val classDef = ImmutableClassDef(
            "Lp/Q;",
            AccessFlags.PUBLIC.value or AccessFlags.ABSTRACT.value,
            "Ljava/lang/Object;",
            emptyList(),
            null,
            emptySet(),
            emptyList(),
            listOf(abstractMethod),
        )
        val pool = DexPool(Opcodes.getDefault())
        pool.internClass(classDef)
        val store = MemoryDataStore()
        pool.writeTo(store)

        val result = DebugInfoPresenceCheck.inspect(apk(store.data))
        assertEquals("抽象方法不计入", 0, result.methods)
        assertTrue(result.isEmpty)
    }
}
