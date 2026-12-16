package io.github.amsonix.molt.internal.bundle

import org.jf.dexlib2.analysis.ClassProvider
import org.jf.dexlib2.iface.ClassDef
import org.jf.dexlib2.immutable.ImmutableClassDef
import org.objectweb.asm.ClassReader
import org.objectweb.asm.Opcodes
import java.io.File
import java.util.zip.ZipFile

/**
 * Minimal class table for Android boot-classpath jars (android.jar and its siblings).
 *
 * The flatten verifier only needs the reference hierarchy: access flags, superclass and
 * interfaces. Keeping only headers (and materializing [ClassDef]s lazily) makes it cheap
 * to add the framework to an existing dex-only [org.jf.dexlib2.analysis.ClassPath].
 * Methods and fields are intentionally absent; type merging must not depend on the stubs.
 */
internal class AndroidFrameworkClassProvider private constructor(
    private val headers: Map<String, Header>,
) : ClassProvider {
    private val classes = HashMap<String, ClassDef>()

    val classCount: Int get() = headers.size

    override fun getClassDef(type: String): ClassDef? {
        // Let ClassPath's reflection provider keep the (more complete) definitions for its
        // six built-in basic classes; the boot jar only has stub methods for them.
        if (type in BASIC_TYPES) return null
        val header = headers[type] ?: return null
        return classes.getOrPut(type) { header.toClassDef(type) }
    }

    private data class Header(
        val access: Int,
        val superclass: String?,
        val interfaces: List<String>,
    ) {
        fun toClassDef(type: String): ClassDef = ImmutableClassDef(
            type,
            access,
            superclass,
            interfaces,
            null,
            emptySet(),
            emptyList(),
            emptyList(),
            emptyList(),
            emptyList(),
        )
    }

    companion object {
        private val BASIC_TYPES = setOf(
            "Ljava/lang/Object;",
            "Ljava/lang/Class;",
            "Ljava/lang/Cloneable;",
            "Ljava/io/Serializable;",
            "Ljava/lang/String;",
            "Ljava/lang/Throwable;",
        )

        fun load(bootJars: Iterable<File>): AndroidFrameworkClassProvider {
            val headers = HashMap<String, Header>()
            for (file in bootJars) {
                if (!file.isFile) continue
                ZipFile(file).use { zip ->
                    val entries = zip.entries()
                    while (entries.hasMoreElements()) {
                        val entry = entries.nextElement()
                        val name = entry.name
                        if (!name.endsWith(".class") || name.startsWith("META-INF/")) continue
                        val bytes = zip.getInputStream(entry).use { it.readBytes() }
                        val reader = ClassReader(bytes)
                        val internalName = reader.className
                        if (internalName == "module-info" || internalName.endsWith("/module-info")) continue
                        val isInterface = reader.access and Opcodes.ACC_INTERFACE != 0
                        val header = Header(
                            access = reader.access,
                            // DEX class defs have no superclass for interfaces.
                            superclass = if (isInterface) null else reader.superName?.let { "L$it;" },
                            interfaces = reader.interfaces.map { "L$it;" },
                        )
                        headers.putIfAbsent("L$internalName;", header)
                    }
                }
            }
            return AndroidFrameworkClassProvider(headers)
        }
    }
}
