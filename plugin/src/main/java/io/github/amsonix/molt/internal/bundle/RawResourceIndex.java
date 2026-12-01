package io.github.amsonix.molt.internal.bundle;

import com.android.aapt.Resources;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 从 <code>resources.arsc</code> 生成"资源 id → 最终文件路径"索引。
 *
 * <p>用途：<code>res/raw/</code> 的加密（P0 第 2/3 步）。运行时 <code>Resources.openRawResource(int)</code>
 * 拿到的只是 id，要定位到具体文件必须有一张表；这张表只能在打包后、资源名改名完成后生成，
 * 因为文件路径会随改名变化。
 *
 * <p>索引以**改写后的表**为准（调用方先跑 {@link ApkResourceTableRewriter#rewrite} 再调用本类），
 * 这样路径就是产物里的最终路径，运行时不需要再做任何拼接。
 */
final class RawResourceIndex {

    private RawResourceIndex() {
    }

    /**
     * 收集指定资源类型（通常是 <code>raw</code>）下每条资源的完整 id 与文件路径。
     *
     * <p>只收**有文件**的配置值：<code>res/raw</code> 是文件型资源；没有文件的条目（理论上不存在）
     * 会被跳过而不是猜一个路径。
     */
    static Map<Integer, String> collect(Resources.ResourceTable table, String typeName) {
        Map<Integer, String> index = new LinkedHashMap<>();
        if (table == null) return index;
        for (Resources.Package pkg : table.getPackageList()) {
            int packageId = pkg.getPackageId().getId();
            for (Resources.Type type : pkg.getTypeList()) {
                if (!typeName.equals(type.getName())) continue;
                int typeId = type.getTypeId().getId();
                for (Resources.Entry entry : type.getEntryList()) {
                    int entryId = entry.getEntryId().getId();
                    for (Resources.ConfigValue configValue : entry.getConfigValueList()) {
                        if (!configValue.getValue().getItem().hasFile()) continue;
                        String path = configValue.getValue().getItem().getFile().getPath();
                        if (path == null || path.isEmpty()) continue;
                        int resourceId = (packageId << 24) | (typeId << 16) | entryId;
                        // 同一 id 的多个配置（夜间模式、不同密度）指向同一个文件时保留首个；
                        // 指向不同文件说明该资源有配置差异，此时无法用单一路径解密，跳过并留给上层告警。
                        String existing = index.putIfAbsent(resourceId, path);
                        if (existing != null && !existing.equals(path)) {
                            index.remove(resourceId);
                        }
                    }
                }
            }
        }
        return index;
    }
}
