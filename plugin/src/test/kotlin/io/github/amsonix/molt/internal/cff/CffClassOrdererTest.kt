package io.github.amsonix.molt.internal.cff

import org.junit.Assert.assertEquals
import org.junit.Test

class CffClassOrdererTest {

    private fun sorted(
        names: List<String>,
        priorityClasses: List<String> = emptyList(),
        priorityPackages: List<String> = emptyList(),
    ): List<String> {
        val orderer = CffClassOrderer(priorityClasses, priorityPackages)
        return names.sortedWith(Comparator { first, second -> orderer.compare(first, second) })
    }

    @Test
    fun defaultOrderPutsBusinessClassesBeforeNestedAndGeneratedClasses() {
        val names = listOf(
            "sample/app/R\$id",
            "sample/ui/HomeScreen\$lambda\$1",
            "sample/ui/HomeViewModel",
            "sample/ui/ComposableSingletons\$HomeScreenKt",
            "sample/ui/HomeScreen",
        )

        assertEquals(
            listOf(
                "sample/ui/HomeScreen",
                "sample/ui/HomeViewModel",
                "sample/ui/HomeScreen\$lambda\$1",
                "sample/app/R\$id",
                "sample/ui/ComposableSingletons\$HomeScreenKt",
            ),
            sorted(names),
        )
    }

    @Test
    fun priorityClassesKeepTheirListOrderEvenWhenGeneratedOrNested() {
        val names = listOf(
            "sample/ui/HomeScreen\$lambda\$1",
            "sample/ui/HomeScreen",
            "sample/ui/HomeViewModel",
            "sample/app/R\$id",
        )

        assertEquals(
            listOf(
                "sample/ui/HomeScreen",
                "sample/ui/HomeViewModel",
                "sample/ui/HomeScreen\$lambda\$1",
                "sample/app/R\$id",
            ),
            sorted(names, priorityClasses = listOf("sample.ui.HomeScreen", "sample.ui.HomeViewModel")),
        )
    }

    @Test
    fun loopingBusinessClassesMoveAheadOfSimpleTopLevelClasses() {
        val names = listOf("sample/ui/Simple", "sample/ui/Deep\$lambda\$1", "sample/ui/Loop")
        val orderer = CffClassOrderer(
            priorityClasses = emptyList(),
            priorityPackages = emptyList(),
            loopClasses = setOf("sample/ui/Deep\$lambda\$1"),
        )

        assertEquals(
            listOf("sample/ui/Deep\$lambda\$1", "sample/ui/Loop", "sample/ui/Simple"),
            names.sortedWith(Comparator { first, second -> orderer.compare(first, second) }),
        )
    }

    @Test
    fun aLoopingGeneratedClassStillStaysBehindBusinessClasses() {
        val names = listOf("sample/ui/Simple", "sample/app/R\$id")
        val orderer = CffClassOrderer(
            emptyList(),
            emptyList(),
            loopClasses = setOf("sample/app/R\$id"),
        )

        assertEquals(
            listOf("sample/ui/Simple", "sample/app/R\$id"),
            names.sortedWith(Comparator { first, second -> orderer.compare(first, second) }),
        )
    }

    @Test
    fun priorityPackagesAcceptDottedNamesAndRespectPackageBoundaries() {
        val orderer = CffClassOrderer(emptyList(), listOf("sample.ui.home"))
        assertEquals(
            CffClassOrderer.Tier.PRIORITY_PACKAGE,
            orderer.tier("sample/ui/home/HomeScreen"),
        )
        assertEquals(
            CffClassOrderer.Tier.TOP_LEVEL_BUSINESS,
            orderer.tier("sample/ui/home2/HomeScreen"),
        )
    }
}
