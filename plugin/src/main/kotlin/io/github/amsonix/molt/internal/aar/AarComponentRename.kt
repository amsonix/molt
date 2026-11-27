package io.github.amsonix.molt.internal.aar

import io.github.amsonix.molt.internal.rename.RenameMapping
import java.io.File

/**
 * 整包阶段的组件 / View 改名。
 *
 * 与单模块 AAR 变换的区别：这里的候选**从合并后的包里重新收集**，因为整包含有多个模块的类。
 * 落在 `publicApiPackages` 下的类一律不改——那是消费方按名引用的对外契约，
 * 改名会让宿主工程的 layout / 反射直接失效。
 */
internal object AarComponentRename {

    data class Plan(
        val components: RenameMapping?,
        val views: RenameMapping?,
    ) {
        fun merged(): RenameMapping? = when {
            components != null && views != null -> components.mergedWith(views)
            else -> components ?: views
        }

        fun isEmpty(): Boolean = components == null && views == null
    }

    fun plan(
        aar: File,
        seed: Int,
        protectedPrefixes: List<String>,
        renameComponents: Boolean,
        renameViews: Boolean,
        componentExcludePatterns: List<String> = emptyList(),
        viewExcludePatterns: List<String> = emptyList(),
        targetPackagePrefix: String? = null,
        /**
         * 非空时改用 R8 给的名字（来自 r8-mapping.txt），不再自己派生。
         * 只有真的被 R8 改名（old != new）的候选才进映射；被 keep 的原样跳过。
         */
        r8Mapping: Map<String, String> = emptyMap(),
    ): Plan? {
        if (!renameComponents && !renameViews) return null
        val protected = protectedPrefixes.map { it.trim().trimEnd('.') }.filter { it.isNotEmpty() }
        fun allowed(name: String) = protected.none { name == it || name.startsWith("$it.") }

        fun planFor(
            candidates: Set<String>,
            excludePatterns: List<String>,
            salt: String,
        ): RenameMapping? {
            if (r8Mapping.isNotEmpty()) {
                val fromR8 = linkedMapOf<String, String>()
                candidates.forEach { original ->
                    val renamed = r8Mapping[original] ?: return@forEach
                    if (renamed != original) fromR8[original] = renamed
                }
                return RenameMapping.fromForward(fromR8).takeIf { fromR8.isNotEmpty() }
            }
            return RenameMapping.build(
                candidates = candidates,
                seed = seed,
                excludePatterns = excludePatterns,
                salt = salt,
                targetPackagePrefix = targetPackagePrefix,
            ).takeIf { it.entries().isNotEmpty() }
        }

        val components = if (renameComponents) {
            planFor(
                AarR8Rules.manifestComponentClasses(aar).filter(::allowed).toSet(),
                componentExcludePatterns,
                "sdk-component-rename",
            )
        } else {
            null
        }
        val views = if (renameViews) {
            planFor(
                AarR8Rules.xmlViewClasses(aar).filter(::allowed).toSet(),
                viewExcludePatterns,
                "sdk-view-rename",
            )
        } else {
            null
        }
        val plan = Plan(components, views)
        return if (plan.isEmpty()) null else plan
    }
}
