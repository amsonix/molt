package io.github.amsonix.molt.internal.bundle;

import io.github.amsonix.molt.internal.rename.RenameMapping;

import org.jf.dexlib2.AccessFlags;
import org.jf.dexlib2.analysis.ClassProvider;
import org.jf.dexlib2.iface.ClassDef;
import org.jf.dexlib2.iface.DexFile;
import org.jf.dexlib2.rewriter.DexRewriter;
import org.jf.dexlib2.rewriter.Rewriter;
import org.jf.dexlib2.rewriter.RewriterModule;
import org.jf.dexlib2.rewriter.Rewriters;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Lazy class table spanning all input dex files.
 *
 * <p>D1 verifies flattened methods with dexlib2 MethodAnalyzer. A per-dex class
 * table cannot resolve a superclass/interface that lives in another dex, so the
 * type merge would silently degrade to an unknown type. This provider indexes
 * all classes by their post-rename descriptor and materializes a type-renamed
 * (and, if needed, publicized) class definition only when the analyzer asks for
 * it.
 */
final class DexMappedClassProvider implements ClassProvider {
    private final Map<String, ClassDef> sourceByMappedType = new HashMap<>();
    private final Set<String> publicClassDescriptors;
    private final DexRewriter rewriter;
    private final Map<String, ClassDef> cache = new HashMap<>();

    DexMappedClassProvider(
            List<DexFile> dexFiles,
            RenameMapping mapping,
            Set<String> publicClassDescriptors
    ) {
        final DexTypeRewriter typeRewriter = new DexTypeRewriter(mapping);
        for (DexFile dexFile : dexFiles) {
            for (ClassDef classDef : dexFile.getClasses()) {
                sourceByMappedType.put(typeRewriter.rewrite(classDef.getType()), classDef);
            }
        }
        this.publicClassDescriptors = publicClassDescriptors;
        this.rewriter = new DexRewriter(new RewriterModule() {
            @Override
            public Rewriter<String> getTypeRewriter(Rewriters rewriters) {
                return typeRewriter::rewrite;
            }
        });
    }

    @Override
    public ClassDef getClassDef(String type) {
        synchronized (cache) {
            ClassDef cached = cache.get(type);
            if (cached != null) return cached;
        }
        ClassDef original = sourceByMappedType.get(type);
        if (original == null) return null;
        ClassDef rewritten = rewriter.getClassDefRewriter().rewrite(original);
        if (publicClassDescriptors.contains(original.getType())
                && !AccessFlags.PUBLIC.isSet(rewritten.getAccessFlags())) {
            rewritten = publicize(rewritten);
        }
        synchronized (cache) {
            cache.put(type, rewritten);
        }
        return rewritten;
    }

    private static ClassDef publicize(ClassDef classDef) {
        return new org.jf.dexlib2.immutable.ImmutableClassDef(
                classDef.getType(),
                classDef.getAccessFlags() | AccessFlags.PUBLIC.getValue(),
                classDef.getSuperclass(),
                classDef.getInterfaces(),
                classDef.getSourceFile(),
                classDef.getAnnotations(),
                classDef.getStaticFields(),
                classDef.getInstanceFields(),
                classDef.getDirectMethods(),
                classDef.getVirtualMethods()
        );
    }
}
