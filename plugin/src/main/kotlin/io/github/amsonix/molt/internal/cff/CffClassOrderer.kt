package io.github.amsonix.molt.internal.cff

/**
 * Deterministic class order for the CFF method budget.
 *
 * The task used to spend `maxFlattenedMethods` in input-jar order, so the cap silently
 * depended on compiler/AGP ordering. This orderer puts user-prioritized classes first, then
 * loop-bearing business classes (they carry control flow worth protecting), then top-level
 * business classes, nested/lambda classes, and finally generated classes (R, BuildConfig,
 * Compose singletons, Hilt/Databinding, synthetic classes). The class name is the final
 * stable tie-breaker. It never excludes anything.
 */
internal class CffClassOrderer(
    priorityClasses: List<String>,
    priorityPackages: List<String>,
    private val loopClasses: Set<String> = emptySet(),
) {

    enum class Tier(val label: String) {
        PRIORITY_CLASS("priorityClasses"),
        PRIORITY_PACKAGE("priorityPackages"),
        TOP_LEVEL_BUSINESS("top-level"),
        NESTED_BUSINESS("nested"),
        GENERATED("generated"),
    }

    private val priorityClassIndex: Map<String, Int> = priorityClasses
        .mapNotNull { normalizeClassName(it) }
        .distinct()
        .withIndex()
        .associate { it.value to it.index }

    private val priorityPackages: List<String> = priorityPackages
        .mapNotNull { normalizePackage(it) }
        .distinct()

    fun tier(internalName: String): Tier {
        if (internalName in priorityClassIndex) return Tier.PRIORITY_CLASS
        if (priorityPackages.any { matchesPackage(internalName, it) }) return Tier.PRIORITY_PACKAGE
        if (CffClassTransformer.isLikelyGeneratedClass(internalName)) return Tier.GENERATED
        val simple = internalName.substringAfterLast('/')
        return if ('$' in simple) Tier.NESTED_BUSINESS else Tier.TOP_LEVEL_BUSINESS
    }

    fun compare(first: String, second: String): Int {
        val firstTier = tier(first)
        val secondTier = tier(second)
        val firstGroup = group(first, firstTier)
        val secondGroup = group(second, secondTier)
        if (firstGroup != secondGroup) return firstGroup.compareTo(secondGroup)
        if (firstGroup <= PRIORITY_PACKAGE_GROUP) {
            val firstIndex = priorityIndex(first, firstTier)
            val secondIndex = priorityIndex(second, secondTier)
            if (firstIndex != secondIndex) return firstIndex.compareTo(secondIndex)
        }
        return first.compareTo(second)
    }

    /**
     * Priority classes/packages keep their configured order. Among ordinary business classes,
     * loop-bearing classes come before simple accessors/DTOs; nested classes remain below
     * top-level ones when neither has a loop, and generated classes are always last.
     */
    private fun group(internalName: String, tier: Tier): Int = when (tier) {
        Tier.PRIORITY_CLASS -> PRIORITY_CLASS_GROUP
        Tier.PRIORITY_PACKAGE -> PRIORITY_PACKAGE_GROUP
        Tier.TOP_LEVEL_BUSINESS, Tier.NESTED_BUSINESS -> when {
            internalName in loopClasses -> LOOP_BUSINESS_GROUP
            tier == Tier.TOP_LEVEL_BUSINESS -> TOP_LEVEL_BUSINESS_GROUP
            else -> NESTED_BUSINESS_GROUP
        }
        Tier.GENERATED -> GENERATED_GROUP
    }

    private fun priorityIndex(internalName: String, tier: Tier): Int =
        when (tier) {
            Tier.PRIORITY_CLASS -> priorityClassIndex[internalName] ?: 0
            Tier.PRIORITY_PACKAGE ->
                priorityPackages.indexOfFirst { matchesPackage(internalName, it) }
            else -> 0
        }

    private fun normalizeClassName(value: String): String? {
        val normalized = value.trim().removeSuffix(".class").replace('.', '/')
        return normalized.ifEmpty { null }
    }

    private fun normalizePackage(value: String): String? {
        val normalized = value.trim().replace('.', '/').trim('/')
        return if (normalized.isEmpty()) null else "$normalized/"
    }

    private fun matchesPackage(internalName: String, prefix: String): Boolean {
        if (!internalName.startsWith(prefix)) return false
        if (prefix.endsWith("/")) return true
        return internalName.length == prefix.length || internalName[prefix.length] == '/'
    }

    private companion object {
        const val PRIORITY_CLASS_GROUP = 0
        const val PRIORITY_PACKAGE_GROUP = 1
        const val LOOP_BUSINESS_GROUP = 2
        const val TOP_LEVEL_BUSINESS_GROUP = 3
        const val NESTED_BUSINESS_GROUP = 4
        const val GENERATED_GROUP = 5
    }
}
