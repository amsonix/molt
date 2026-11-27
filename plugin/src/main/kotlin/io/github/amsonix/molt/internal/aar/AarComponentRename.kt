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
    ): Plan? {
        if (!renameComponents && !renameViews) return null
        val protected = protectedPrefixes.map { it.trim().trimEnd('.') }.filter { it.isNotEmpty() }
        fun allowed(name: String) = protected.none { name == it || name.startsWith("$it.") }

        val components = if (renameComponents) {
            RenameMapping.build(
                candidates = AarR8Rules.manifestComponentClasses(aar).filter(::allowed).toSet(),
                seed = seed,
                excludePatterns = componentExcludePatterns,
                salt = "sdk-component-rename",
                targetPackagePrefix = targetPackagePrefix,
            ).takeIf { it.entries().isNotEmpty() }
        } else {
            null
        }
        val views = if (renameViews) {
            RenameMapping.build(
                candidates = AarR8Rules.xmlViewClasses(aar).filter(::allowed).toSet(),
                seed = seed,
                excludePatterns = viewExcludePatterns,
                salt = "sdk-view-rename",
                targetPackagePrefix = targetPackagePrefix,
            ).takeIf { it.entries().isNotEmpty() }
        } else {
            null
        }
        val plan = Plan(components, views)
        return if (plan.isEmpty()) null else plan
    }
}
