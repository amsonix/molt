package io.github.amsonix.molt.internal.bundle;

import org.jf.dexlib2.analysis.ClassProvider;
import org.jf.dexlib2.iface.ClassDef;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** In-memory class table used to build a dexlib2 type-analysis ClassPath for one dex. */
final class DexTypeClassProvider implements ClassProvider {
    private final Map<String, ClassDef> byType;

    DexTypeClassProvider(List<ClassDef> classes) {
        this.byType = new HashMap<>(classes.size() * 2);
        for (ClassDef classDef : classes) {
            byType.put(classDef.getType(), classDef);
        }
    }

    @Override
    public ClassDef getClassDef(String type) {
        return byType.get(type);
    }
}
