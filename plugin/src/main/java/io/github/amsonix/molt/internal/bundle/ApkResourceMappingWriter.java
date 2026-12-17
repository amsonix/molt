package io.github.amsonix.molt.internal.bundle;

import com.android.aapt.Resources;
import io.github.amsonix.molt.internal.reschiper.bundle.ResourceMapping;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** 将 APK arsc 混淆 plan 写入 ResChiper 兼容的 resources-mapping.txt。 */
final class ApkResourceMappingWriter {

    private ApkResourceMappingWriter() {
    }

    static void write(
            Resources.ResourceTable table,
            ApkResourceTableRewriter.Plan plan,
            File outputFile
    ) throws IOException {
        ResourceMapping mapping = new ResourceMapping();
        Map<String, String> entryIds = collectEntryIds(table);
        for (Map.Entry<String, String> entry : plan.directoryNameMap.entrySet()) {
            mapping.putDirMapping(entry.getKey(), entry.getValue());
        }
        for (Map.Entry<String, String> entry : plan.filePathMap.entrySet()) {
            mapping.putEntryFileMapping(entry.getKey(), entry.getValue());
            String id = entryIds.get(entry.getKey());
            if (id != null) {
                mapping.addResourcePathAndId(entry.getKey(), id);
            }
        }
        for (Map.Entry<String, String> entry : plan.entryNameMap.entrySet()) {
            mapping.putApkResourceMapping(entry.getKey(), entry.getValue());
            String id = entryIds.get(entry.getKey());
            if (id != null) {
                mapping.addResourceNameAndId(entry.getKey(), id);
            }
        }
        addUnrewrittenRawFileMappings(table, plan, entryIds, mapping);
        Files.createDirectories(outputFile.getParentFile().toPath());
        mapping.writeMappingToFile(outputFile.toPath());
    }

    /**
     * Keep resources are not rewritten by the APK plan, so their file paths are absent from
     * {@link ApkResourceTableRewriter.Plan#filePathMap}. The raw-resource encryptor still needs the
     * resource id -> final zip path link after aapt2 has shortened `res/raw/x` to `res/x`.
     * Record an identity path mapping for every unrewritten raw file.
     */
    private static void addUnrewrittenRawFileMappings(
            Resources.ResourceTable table,
            ApkResourceTableRewriter.Plan plan,
            Map<String, String> entryIds,
            ResourceMapping mapping
    ) {
        Set<String> coveredPaths = new HashSet<>(plan.filePathMap.keySet());
        Set<String> coveredNames = new HashSet<>(plan.entryNameMap.keySet());
        for (Resources.Package pkg : table.getPackageList()) {
            for (Resources.Type type : pkg.getTypeList()) {
                if (!"raw".equals(type.getName())) {
                    continue;
                }
                for (Resources.Entry entry : type.getEntryList()) {
                    String resourceKey = type.getName() + "/" + entry.getName();
                    if (coveredNames.add(resourceKey)) {
                        // Kept raw names are unchanged, but RawResourcePaths still needs the
                        // id -> original name side of the join to select the file by resource id.
                        mapping.putApkResourceMapping(resourceKey, entry.getName());
                        String id = entryIds.get(resourceKey);
                        if (id != null) {
                            mapping.addResourceNameAndId(resourceKey, id);
                        }
                    }
                    for (Resources.ConfigValue configValue : entry.getConfigValueList()) {
                        if (!configValue.getValue().getItem().hasFile()) {
                            continue;
                        }
                        String path = configValue.getValue().getItem().getFile().getPath()
                                .replace('\\', '/');
                        if (!coveredPaths.add(path)) {
                            continue;
                        }
                        mapping.putEntryFileMapping(path, path);
                        String id = entryIds.get(path);
                        if (id != null) {
                            mapping.addResourcePathAndId(path, id);
                        }
                    }
                }
            }
        }
    }

    private static Map<String, String> collectEntryIds(Resources.ResourceTable table) {
        Map<String, String> ids = new HashMap<>();
        for (Resources.Package pkg : table.getPackageList()) {
            int packageId = pkg.getPackageId().getId();
            for (Resources.Type type : pkg.getTypeList()) {
                int typeId = type.getTypeId().getId();
                String typeName = type.getName();
                for (Resources.Entry entry : type.getEntryList()) {
                    int entryId = entry.getEntryId().getId();
                    int fullId = (packageId << 24) | (typeId << 16) | (entryId & 0xffff);
                    String formatted = String.format("0x%08x", fullId);
                    ids.put(typeName + "/" + entry.getName(), formatted);
                    for (Resources.ConfigValue configValue : entry.getConfigValueList()) {
                        if (!configValue.getValue().getItem().hasFile()) {
                            continue;
                        }
                        String path = configValue.getValue().getItem().getFile().getPath()
                                .replace('\\', '/');
                        ids.put(path, formatted);
                    }
                }
            }
        }
        return ids;
    }
}
