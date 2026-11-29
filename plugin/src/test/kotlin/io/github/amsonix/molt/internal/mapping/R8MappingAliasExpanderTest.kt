package io.github.amsonix.molt.internal.mapping

import io.github.amsonix.molt.internal.rename.RenameMapping
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

class R8MappingAliasExpanderTest {

    @Test
    fun expand_linksR8AliasToShellTarget() {
        val shell = RenameMapping.fromForward(
            mapOf("com.example.app.view.web.WebViewMainFragment" to "p8.o1"),
        )
        val r8File = File.createTempFile("r8-mapping", ".txt").apply {
            writeText(
                """
                com.example.app.view.web.WebViewMainFragment -> com.example.app.view.web.a:
                    void onCreate() -> onCreate
                """.trimIndent(),
            )
            deleteOnExit()
        }

        val expanded = R8MappingAliasExpander.expand(shell, r8File)!!

        assertEquals("p8.o1", expanded.resolve("com.example.app.view.web.WebViewMainFragment"))
        assertEquals("p8.o1", expanded.resolve("com.example.app.view.web.a"))
    }

    /**
     * post-R8 下嵌套类已有自己的混淆名，不跟随外层。
     *
     * 跟随会把 `l7` 这种默认包里的 lambda 搬进外层的新包，触碰 protected/包私有
     * 访问边界；新名字还会把原名拼进去（`$onCreate$5`），反而泄漏。
     */
    @Test
    fun expand_doesNotFollowOuterForNestedLambda() {
        val shell = RenameMapping.fromForward(
            mapOf("com.example.Outer" to "x.y.z"),
        )
        val r8File = File.createTempFile("r8-mapping-inner", ".txt").apply {
            writeText("com.example.Outer${'$'}1 -> com.example.a${'$'}b:\n")
            deleteOnExit()
        }

        val expanded = R8MappingAliasExpander.expand(shell, r8File)!!

        // 未混淆路径的 resolve 仍跟随（行为不变）
        assertEquals("x.y.z${'$'}1", expanded.resolve("com.example.Outer${'$'}1"))
        // post-R8 的短名不建别名：保持原样
        assertNull(expanded.resolve("com.example.a${'$'}b"))
        assertNull(expanded.resolveExact("com.example.a${'$'}b"))
    }

    /** 显式声明为组件的嵌套类（自己的精确条目）仍必须改名。 */
    @Test
    fun expand_keepsNestedComponentThatHasItsOwnEntry() {
        val shell = RenameMapping.fromForward(
            mapOf(
                "com.example.Outer" to "x.y.z",
                "com.example.Outer${'$'}InnerActivity" to "p.q.r",
            ),
        )
        val r8File = File.createTempFile("r8-mapping-inner-component", ".txt").apply {
            writeText("com.example.Outer${'$'}InnerActivity -> k9:\n")
            deleteOnExit()
        }

        val expanded = R8MappingAliasExpander.expand(shell, r8File)!!

        assertEquals("p.q.r", expanded.resolve("k9"))
    }

    @Test
    fun expand_returnsNullInNullOut() {
        assertNull(R8MappingAliasExpander.expand(null, null))
    }
}
