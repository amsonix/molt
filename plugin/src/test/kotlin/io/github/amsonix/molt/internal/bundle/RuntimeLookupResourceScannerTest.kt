package io.github.amsonix.molt.internal.bundle

import com.android.aapt.Resources
import org.jf.dexlib2.AccessFlags
import org.jf.dexlib2.Opcode
import org.jf.dexlib2.Opcodes
import org.jf.dexlib2.dexbacked.DexBackedDexFile
import org.jf.dexlib2.immutable.ImmutableClassDef
import org.jf.dexlib2.immutable.ImmutableMethod
import org.jf.dexlib2.immutable.ImmutableMethodImplementation
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction10x
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction21c
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction35c
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction3rc
import org.jf.dexlib2.immutable.reference.ImmutableMethodReference
import org.jf.dexlib2.immutable.reference.ImmutableStringReference
import org.jf.dexlib2.writer.pool.DexPool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 运行时按名查找资源的扫描。
 *
 * 背景：资源名混淆重写 arsc 后，`Resources.getIdentifier("x", ...)` 返回 0，
 * 紧接着 `getString(0)` 抛 `Resources$NotFoundException`（1.5.0 真实工程崩过）。
 * 扫描器负责把这些名字找出来交给 keep 白名单。
 */
class RuntimeLookupResourceScannerTest {

    private val resourcesType = "Landroid/content/res/Resources;"

    private val identifierRef = ImmutableMethodReference(
        resourcesType,
        "getIdentifier",
        listOf("Ljava/lang/String;", "Ljava/lang/String;", "Ljava/lang/String;"),
        "I",
    )

    private fun dexWith(instructions: List<org.jf.dexlib2.iface.instruction.Instruction>): DexBackedDexFile =
        DexBackedDexFile.fromInputStream(null, ByteArrayInputStream(dexBytesWith(instructions)))

    private fun dexBytesWith(instructions: List<org.jf.dexlib2.iface.instruction.Instruction>): ByteArray {
        val method = ImmutableMethod(
            "Lfixture/Probe;",
            "probe",
            emptyList(),
            "V",
            AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
            null,
            null,
            ImmutableMethodImplementation(4, instructions, emptyList(), emptyList()),
        )
        val classDef = ImmutableClassDef(
            "Lfixture/Probe;",
            AccessFlags.PUBLIC.value,
            "Ljava/lang/Object;", // superclass
            emptyList(), // interfaces
            null, // sourceFile
            emptySet(), // annotations
            emptyList(), // fields
            listOf(method), // methods
        )
        val pool = DexPool(Opcodes.getDefault())
        pool.internClass(classDef)
        val store = org.jf.dexlib2.writer.io.MemoryDataStore()
        pool.writeTo(store)
        return store.data
    }

    /** AAB 的 dex 在 `base/dex/classes*.dex`，不是 APK 根目录——路径错了就一个名字也扫不到。 */
    @Test
    fun scanAabReadsBaseDex() {
        val bytes = dexBytesWith(
            listOf(
                ImmutableInstruction21c(Opcode.CONST_STRING, 0, ImmutableStringReference("dk_category_platform")),
                ImmutableInstruction35c(
                    Opcode.INVOKE_VIRTUAL,
                    3,
                    1, 0, 0, 0, 0,
                    identifierRef,
                ),
                ImmutableInstruction10x(Opcode.RETURN_VOID),
            ),
        )
        val aab = File.createTempFile("app", ".aab")
        aab.deleteOnExit()
        ZipOutputStream(aab.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("base/dex/classes.dex"))
            zip.write(bytes)
            zip.closeEntry()
        }

        val (names, dexCount) = RuntimeLookupResourceScanner.scanAab(aab)

        assertEquals(1, dexCount)
        assertEquals(setOf("dk_category_platform"), names)
    }

    @Test
    fun findsConstantResourceNameBeforeGetIdentifier() {
        val dex = dexWith(
            listOf(
                ImmutableInstruction21c(
                    Opcode.CONST_STRING,
                    0,
                    ImmutableStringReference("dk_category_platform"),
                ),
                ImmutableInstruction35c(
                    Opcode.INVOKE_VIRTUAL,
                    3,
                    1, // registerC = receiver(this)
                    0, // registerD = 资源名
                    0,
                    0,
                    0,
                    identifierRef,
                ),
                ImmutableInstruction10x(Opcode.RETURN_VOID),
            ),
        )

        val names = RuntimeLookupResourceScanner.scanDex(dex)
        assertEquals(setOf("dk_category_platform"), names)
    }

    /** 名字与调用之间夹着参数准备指令（const/4）时仍应找到。 */
    @Test
    fun skipsHarmlessSetupInstructions() {
        val dex = dexWith(
            listOf(
                ImmutableInstruction21c(Opcode.CONST_STRING, 0, ImmutableStringReference("kit_clear_uuid")),
                ImmutableInstruction10x(Opcode.NOP),
                ImmutableInstruction35c(
                    Opcode.INVOKE_VIRTUAL,
                    3,
                    1, // receiver
                    0, // 资源名
                    0,
                    0,
                    0,
                    identifierRef,
                ),
                ImmutableInstruction10x(Opcode.RETURN_VOID),
            ),
        )

        assertEquals(setOf("kit_clear_uuid"), RuntimeLookupResourceScanner.scanDex(dex))
    }

    /** 3rc（寄存器区间）形态的调用也要认。 */
    @Test
    fun handlesRangeInvoke() {
        val dex = dexWith(
            listOf(
                // range 调用里 v0 是 receiver，v1 才是资源名。
                ImmutableInstruction21c(Opcode.CONST_STRING, 1, ImmutableStringReference("dk_kit_cache")),
                ImmutableInstruction3rc(
                    Opcode.INVOKE_VIRTUAL_RANGE,
                    0, // startRegister：0=receiver，1=资源名
                    3,
                    identifierRef,
                ),
                ImmutableInstruction10x(Opcode.RETURN_VOID),
            ),
        )

        assertEquals(setOf("dk_kit_cache"), RuntimeLookupResourceScanner.scanDex(dex))
    }

    @Test
    fun recordsTypePackageAndCallerForEachCallSite() {
        val dex = dexWith(
            listOf(
                ImmutableInstruction21c(Opcode.CONST_STRING, 0, ImmutableStringReference("sdk_setting")),
                ImmutableInstruction21c(Opcode.CONST_STRING, 2, ImmutableStringReference("raw")),
                ImmutableInstruction21c(Opcode.CONST_STRING, 3, ImmutableStringReference("com.sdk")),
                ImmutableInstruction35c(
                    Opcode.INVOKE_VIRTUAL,
                    4,
                    1, // receiver
                    0, // name
                    2, // defType
                    3, // defPackage
                    0,
                    identifierRef,
                ),
                ImmutableInstruction10x(Opcode.RETURN_VOID),
            ),
        )

        val call = RuntimeLookupResourceScanner.scanDexCalls(dex).single()

        assertEquals("sdk_setting", call.name)
        assertEquals("raw", call.defType)
        assertEquals("com.sdk", call.defPackage)
        assertEquals("Lfixture/Probe;", call.callerClass)
        assertEquals("probe", call.callerMethod)
    }

    @Test
    fun resolvesQualifiedAppResourceNamesAndKeepsOnlyAppNames() {
        val table = Resources.ResourceTable.newBuilder()
            .addPackage(
                Resources.Package.newBuilder()
                    .setPackageName("com.example.app")
                    .addType(
                        Resources.Type.newBuilder()
                            .setName("raw")
                            .addEntry(Resources.Entry.newBuilder().setName("probe")),
                    ),
            )
            .build()

        val (resolved, unresolved) = RuntimeLookupResourceScanner.resolveTypes(
            table,
            setOf(
                "com.example.app:raw/probe",
                "android:id/alertTitle",
                "other.sdk:raw/probe",
                "com.example.app:raw/missing",
                "probe",
            ),
        )

        assertEquals(setOf("probe"), resolved["raw"])
        assertTrue(
            "非应用自有/不存在的名字必须留在 unresolved: $unresolved",
            unresolved.containsAll(
                setOf(
                    "android:id/alertTitle",
                    "other.sdk:raw/probe",
                    "com.example.app:raw/missing",
                ),
            ),
        )
    }

    @Test
    fun classifiesUnresolvedNamesByExplicitPackageAndCallerOrigin() {
        val calls = listOf(
            RuntimeLookupResourceScanner.CallSite(
                "status_bar_height", "dimen", "android", "Lcom/sdk/Util;", "read",
            ),
            RuntimeLookupResourceScanner.CallSite(
                "android:id/alertTitle", null, null, "Lcom/applovin/Ad;", "show",
            ),
            RuntimeLookupResourceScanner.CallSite(
                "sdk_setting", "raw", null, "Lcom/sdk/Util;", "read",
            ),
            RuntimeLookupResourceScanner.CallSite(
                "app_dynamic", null, null, "Lcom/example/app/Ui;", "read",
            ),
            RuntimeLookupResourceScanner.CallSite(
                "obf_dynamic", null, null, "Lz9;", "read",
            ),
        )
        val scope = ProjectScope(
            finalClassTypes = setOf("Lz9;"),
            packagePrefixes = listOf("com.example.app."),
        )
        val names = calls.mapTo(linkedSetOf()) { it.name }

        val result = RuntimeLookupResourceScanner.classifyUnresolved(
            calls = calls,
            unresolved = names,
            projectPackagePrefixes = listOf("com.example.app."),
            projectScope = scope,
        )

        assertEquals(setOf("status_bar_height", "android:id/alertTitle"), result.platform)
        assertEquals(setOf("sdk_setting"), result.thirdParty)
        assertEquals(setOf("app_dynamic", "obf_dynamic"), result.appOwned)
    }

    /** 不是 getIdentifier 的调用不能被误认为资源查找（否则会把无关字符串当成资源名）。 */
    @Test
    fun ignoresUnrelatedMethodCalls() {
        val dex = dexWith(
            listOf(
                ImmutableInstruction21c(Opcode.CONST_STRING, 0, ImmutableStringReference("not_a_resource")),
                ImmutableInstruction35c(
                    Opcode.INVOKE_VIRTUAL,
                    1,
                    1,
                    0,
                    0,
                    0,
                    0,
                    ImmutableMethodReference(
                        "Ljava/lang/StringBuilder;",
                        "append",
                        listOf("Ljava/lang/String;"),
                        "Ljava/lang/StringBuilder;",
                    ),
                ),
                ImmutableInstruction10x(Opcode.RETURN_VOID),
            ),
        )

        assertTrue(RuntimeLookupResourceScanner.scanDex(dex).isEmpty())
    }

    @Test
    fun emptyWhenNoCalls() {
        val dex = dexWith(listOf(ImmutableInstruction10x(Opcode.RETURN_VOID)))
        assertTrue(RuntimeLookupResourceScanner.scanDex(dex).isEmpty())
    }
}
