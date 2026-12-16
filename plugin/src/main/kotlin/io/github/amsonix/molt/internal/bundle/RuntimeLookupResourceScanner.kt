package io.github.amsonix.molt.internal.bundle

import com.android.aapt.Resources
import org.jf.dexlib2.dexbacked.DexBackedDexFile
import org.jf.dexlib2.iface.instruction.Instruction
import org.jf.dexlib2.iface.instruction.ReferenceInstruction
import org.jf.dexlib2.iface.instruction.formats.Instruction35c
import org.jf.dexlib2.iface.instruction.formats.Instruction3rc
import org.jf.dexlib2.iface.reference.MethodReference
import org.jf.dexlib2.iface.reference.StringReference
import java.io.File
import java.util.zip.ZipFile

/**
 * Finds resource names looked up by name at runtime so resource-name obfuscation does not
 * rename them away. `Resources.getIdentifier("dk_category_platform", ...)` must keep returning
 * an id after `resources.arsc` names are rewritten.
 *
 * The scanner records the whole call shape (name / defType / defPackage / caller) because an
 * unresolved name still has to be classified: a caller inside the app is much more valuable
 * evidence of an app-owned (or dynamic) lookup than a caller in a third-party SDK. Names are
 * never kept merely because they exist, though: only names found in the app resource table are
 * added to the keep set.
 */
internal object RuntimeLookupResourceScanner {

    private const val RESOURCES = "Landroid/content/res/Resources;"
    private const val GET_IDENTIFIER = "getIdentifier"
    private const val ANDROID_PACKAGE = "android"

    data class CallSite(
        val name: String,
        val defType: String?,
        val defPackage: String?,
        val callerClass: String,
        val callerMethod: String,
    )

    data class ScanResult(
        val calls: List<CallSite>,
        val dexCount: Int,
    ) {
        val names: Set<String> = calls.mapTo(linkedSetOf()) { it.name }
    }

    enum class UnresolvedKind { PLATFORM, THIRD_PARTY, APP_OWNED }

    data class Classification(
        val platform: Set<String> = emptySet(),
        val thirdParty: Set<String> = emptySet(),
        val appOwned: Set<String> = emptySet(),
    ) {
        val unresolved: Set<String> get() = platform + thirdParty + appOwned

        fun summary(): String = buildString {
            append("平台/框架=").append(platform.size)
            if (platform.isNotEmpty()) append('[').append(platform.sorted().joinToString(",")).append(']')
            append("；三方/外部=").append(thirdParty.size)
            if (thirdParty.isNotEmpty()) append('[').append(thirdParty.sorted().joinToString(",")).append(']')
            append("；应用自有/动态=").append(appOwned.size)
            if (appOwned.isNotEmpty()) append('[').append(appOwned.sorted().joinToString(",")).append(']')
        }
    }

    /** `name` may be a bare resource name or the documented `package:type/name` form. */
    private data class ParsedName(
        val packageName: String?,
        val type: String?,
        val name: String,
    )

    /** Scan every dex in an APK. */
    fun scanApkCalls(apk: File): ScanResult {
        val calls = ArrayList<CallSite>()
        var dexCount = 0
        ZipFile(apk).use { zip ->
            zip.entries().asSequence()
                .filter { !it.isDirectory && it.name.matches(Regex("""classes\d*\.dex""")) }
                .forEach { entry ->
                    val bytes = zip.getInputStream(entry).use { it.readBytes() }
                    dexCount++
                    calls += scanDexCalls(DexBackedDexFile.fromInputStream(null, bytes.inputStream()))
                }
        }
        return ScanResult(calls, dexCount)
    }

    /** Scan every dex in an AAB (`base/dex/classes*.dex`). */
    fun scanAabCalls(aab: File): ScanResult {
        val calls = ArrayList<CallSite>()
        var dexCount = 0
        ZipFile(aab).use { zip ->
            zip.entries().asSequence()
                .filter { !it.isDirectory && it.name.matches(Regex("""base/dex/classes\d*\.dex""")) }
                .forEach { entry ->
                    val bytes = zip.getInputStream(entry).use { it.readBytes() }
                    dexCount++
                    calls += scanDexCalls(DexBackedDexFile.fromInputStream(null, bytes.inputStream()))
                }
        }
        return ScanResult(calls, dexCount)
    }

    /** Compatibility wrapper for callers that only need names. */
    fun scanApk(apk: File): Pair<Set<String>, Int> {
        val result = scanApkCalls(apk)
        return result.names to result.dexCount
    }

    /** Compatibility wrapper for callers that only need names. */
    fun scanAab(aab: File): Pair<Set<String>, Int> {
        val result = scanAabCalls(aab)
        return result.names to result.dexCount
    }

    fun scanDex(dexFile: DexBackedDexFile): Set<String> =
        scanDexCalls(dexFile).mapTo(linkedSetOf()) { it.name }

    fun scanDexCalls(dexFile: DexBackedDexFile): List<CallSite> {
        val calls = ArrayList<CallSite>()
        for (classDef in dexFile.classes) {
            for (method in classDef.directMethods + classDef.virtualMethods) {
                val instructions = method.implementation?.instructions?.toList() ?: continue
                for (index in instructions.indices) {
                    val registers = callRegisters(instructions[index]) ?: continue
                    // getIdentifier is an instance method: registerC is receiver(this), so the
                    // resource name is the second argument, not the first.
                    val nameRegister = registers.getOrNull(1) ?: continue
                    val name = findConstStringBefore(instructions, index, nameRegister) ?: continue
                    calls += CallSite(
                        name = name,
                        defType = registers.getOrNull(2)
                            ?.let { findConstStringBefore(instructions, index, it) },
                        defPackage = registers.getOrNull(3)
                            ?.let { findConstStringBefore(instructions, index, it) },
                        callerClass = classDef.type,
                        callerMethod = method.name,
                    )
                }
            }
        }
        return calls
    }

    private fun callRegisters(instruction: Instruction): IntArray? {
        val reference = (instruction as? ReferenceInstruction)?.reference as? MethodReference ?: return null
        if (reference.definingClass != RESOURCES || reference.name != GET_IDENTIFIER) return null
        return when (instruction) {
            is Instruction35c -> intArrayOf(
                instruction.registerC, instruction.registerD, instruction.registerE,
                instruction.registerF, instruction.registerG,
            ).take(instruction.registerCount).toIntArray()
            is Instruction3rc -> IntArray(instruction.registerCount) { instruction.startRegister + it }
            else -> null
        }
    }

    /**
     * Walk backwards for a constant written to [register]. Parameter setup may contain
     * const/move/nop instructions; anything else stops the scan because the value could have
     * come from an arbitrary computation.
     */
    private fun findConstStringBefore(
        instructions: List<Instruction>,
        callIndex: Int,
        register: Int,
    ): String? {
        var index = callIndex - 1
        while (index >= 0) {
            val instruction = instructions[index]
            if (instruction is ReferenceInstruction) {
                val stringRef = instruction.reference as? StringReference
                if (stringRef != null && writesRegister(instruction, register)) {
                    return stringRef.string
                }
            }
            if (!isSafeToSkip(instruction)) return null
            index--
        }
        return null
    }

    private fun writesRegister(instruction: Instruction, register: Int): Boolean =
        when (instruction) {
            is org.jf.dexlib2.iface.instruction.OneRegisterInstruction ->
                instruction.registerA == register
            else -> false
        }

    private fun isSafeToSkip(instruction: Instruction): Boolean {
        val opcode = instruction.opcode
        return opcode.name.startsWith("const") ||
            opcode.name.startsWith("move") ||
            opcode.name.startsWith("nop")
    }

    /**
     * Resolve candidate names (including `package:type/name`) against the app's resource table.
     * `resolved` values are unqualified resource names suitable for keep rules; `unresolved`
     * preserves the original spelling for classification and logging.
     */
    fun resolveTypes(table: Resources.ResourceTable, names: Set<String>): Pair<Map<String, Set<String>>, Set<String>> {
        if (names.isEmpty()) return emptyMap<String, Set<String>>() to emptySet()

        val byName = HashMap<String, MutableSet<String>>()
        val packageNames = HashSet<String>()
        table.packageList.forEach { pkg ->
            packageNames += pkg.packageName
            pkg.typeList.forEach { type ->
                val typeName = type.name
                type.entryList.forEach { entry ->
                    val entryName = entry.name
                    if (entryName.isNotEmpty()) {
                        byName.getOrPut(entryName) { linkedSetOf() }.add(typeName)
                    }
                }
            }
        }

        val resolved = linkedMapOf<String, MutableSet<String>>()
        val unresolved = linkedSetOf<String>()
        names.forEach { original ->
            val parsed = parseName(original)
            if (parsed.packageName == ANDROID_PACKAGE) {
                unresolved += original
                return@forEach
            }
            if (parsed.packageName != null && parsed.packageName !in packageNames) {
                unresolved += original
                return@forEach
            }
            val types = byName[parsed.name]
            if (types.isNullOrEmpty() || (parsed.type != null && parsed.type !in types)) {
                unresolved += original
            } else {
                val keepTypes = if (parsed.type != null) setOf(parsed.type) else types
                keepTypes.forEach { type ->
                    resolved.getOrPut(type) { linkedSetOf() } += parsed.name
                }
            }
        }
        return resolved.mapValues { it.value.toSet() } to unresolved
    }

    private fun parseName(raw: String): ParsedName {
        val qualified = Regex("""^([^:]+):([^/]+)/(.+)$""").matchEntire(raw)
        if (qualified != null) {
            return ParsedName(qualified.groupValues[1], qualified.groupValues[2], qualified.groupValues[3])
        }
        val typed = Regex("""^([^/]+)/(.+)$""").matchEntire(raw)
        if (typed != null) {
            return ParsedName(null, typed.groupValues[1], typed.groupValues[2])
        }
        return ParsedName(null, null, raw)
    }

    /**
     * Classify names that could not be resolved. Explicit `android` package/prefix wins; then a
     * caller whose final class maps back into the project is treated as app-owned; everything
     * else is evidence of a third-party/optional lookup.
     */
    fun classifyUnresolved(
        calls: List<CallSite>,
        unresolved: Set<String>,
        projectPackagePrefixes: List<String>,
        projectScope: ProjectScope? = null,
    ): Classification {
        val platform = linkedSetOf<String>()
        val thirdParty = linkedSetOf<String>()
        val appOwned = linkedSetOf<String>()
        val byName = calls.groupBy { it.name }
        for (name in unresolved) {
            val sites = byName[name].orEmpty()
            val explicitPackages = sites.mapNotNull { site ->
                parseName(site.name).packageName ?: site.defPackage
            }.filter { it.isNotEmpty() }
            val isPlatform = explicitPackages.any { it == ANDROID_PACKAGE }
            val isAppPackage = explicitPackages.any { matchesProjectPackage(it, projectPackagePrefixes) }
            val hasAppCaller = sites.any { site ->
                projectScope?.contains(site.callerClass) ?: matchesProjectClass(site.callerClass, projectPackagePrefixes)
            }
            when {
                isPlatform -> platform += name
                isAppPackage || hasAppCaller -> appOwned += name
                else -> thirdParty += name
            }
        }
        return Classification(platform, thirdParty, appOwned)
    }

    private fun matchesProjectPackage(packageName: String, prefixes: List<String>): Boolean =
        prefixes.any { prefix ->
            if (prefix.isEmpty()) return@any false
            val normalized = if (prefix.endsWith(".")) prefix else "$prefix."
            packageName == prefix.trimEnd('.') || packageName.startsWith(normalized)
        }

    private fun matchesProjectClass(classDescriptor: String, prefixes: List<String>): Boolean {
        val dotted = classDescriptor.removePrefix("L").removeSuffix(";").replace('/', '.')
        return prefixes.any { prefix ->
            if (prefix.isEmpty()) return@any false
            val normalized = if (prefix.endsWith(".")) prefix else "$prefix."
            dotted.startsWith(normalized)
        }
    }
}
