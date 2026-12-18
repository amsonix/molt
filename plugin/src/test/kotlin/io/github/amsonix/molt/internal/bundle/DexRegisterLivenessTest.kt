package io.github.amsonix.molt.internal.bundle

import org.jf.dexlib2.Opcode
import org.jf.dexlib2.builder.MethodImplementationBuilder
import org.jf.dexlib2.builder.MutableMethodImplementation
import org.jf.dexlib2.builder.instruction.BuilderInstruction10t
import org.jf.dexlib2.builder.instruction.BuilderInstruction10x
import org.jf.dexlib2.builder.instruction.BuilderInstruction11n
import org.jf.dexlib2.builder.instruction.BuilderInstruction12x
import org.jf.dexlib2.builder.instruction.BuilderInstruction21t
import org.jf.dexlib2.builder.instruction.BuilderInstruction23x
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 活跃性分析的安全边界。
 *
 * 这些断言保护的是"保守"性质：宁可多标 live（少用临时寄存器），也不能把活寄存器判死。
 */
class DexRegisterLivenessTest {

    private fun analysis(builder: MethodImplementationBuilder) =
        DexRegisterLiveness.analyze(MutableMethodImplementation(builder.methodImplementation))

    @Test
    fun marksReadRegistersLiveAfterDefinition() {
        val builder = MethodImplementationBuilder(3)
        builder.addInstruction(BuilderInstruction11n(Opcode.CONST_4, 0, 1))
        builder.addInstruction(BuilderInstruction23x(Opcode.ADD_INT, 1, 0, 2))
        builder.addInstruction(BuilderInstruction10x(Opcode.RETURN_VOID))

        val result = analysis(builder)
        assertNotNull(result)
        assertTrue("v0 在定义后仍被读取", result!!.liveOut(0)!!.get(0))
        assertTrue("v2 被后续指令读取", result.liveOut(0)!!.get(2))
        // 保守近似：读取 v0 时把 v1 也标 live（宽值高半可能不出现在操作数里）。
        assertTrue("保守分析会把相邻高半标 live", result.liveOut(0)!!.get(1))
    }

    @Test
    fun mergesLivenessAcrossBranches() {
        val builder = MethodImplementationBuilder(4)
        builder.addInstruction(BuilderInstruction21t(Opcode.IF_EQZ, 0, builder.getLabel("join")))
        builder.addInstruction(BuilderInstruction23x(Opcode.ADD_INT, 0, 0, 1))
        builder.addLabel("join")
        builder.addInstruction(BuilderInstruction23x(Opcode.ADD_INT, 0, 0, 2))
        builder.addInstruction(BuilderInstruction10x(Opcode.RETURN_VOID))

        val result = analysis(builder)!!
        // 汇合点之后读取 v2：两条前驱路径都必须把它标为 live。
        assertTrue(result.liveOut(0)!!.get(2))
        assertTrue(result.liveOut(1)!!.get(2))
    }

    @Test
    fun exceptionHandlerReadsAreLiveAcrossTryRange() {
        val builder = MethodImplementationBuilder(3)
        builder.addInstruction(BuilderInstruction11n(Opcode.CONST_4, 2, 0))
        val start = builder.addLabel("start")
        builder.addInstruction(BuilderInstruction23x(Opcode.ADD_INT, 0, 0, 1))
        val end = builder.addLabel("end")
        builder.addInstruction(BuilderInstruction10t(Opcode.GOTO, builder.getLabel("after")))
        val handler = builder.addLabel("handler")
        builder.addInstruction(BuilderInstruction23x(Opcode.ADD_INT, 0, 0, 2))
        builder.addLabel("after")
        builder.addInstruction(BuilderInstruction10x(Opcode.RETURN_VOID))
        builder.addCatch("Ljava/lang/Exception;", start, end, handler)

        val result = analysis(builder)!!
        // try 区内：异常边让 handler 读取的 v2 保持 live。
        assertTrue("try 区内 v2 必须 live", result.liveOut(1)!!.get(2))
        // try 区外：没有异常边，普通路径不会进入 handler。
        assertFalse("try 区外 v2 不再 live", result.liveOut(2)!!.get(2))
    }

    @Test
    fun twoAddressArithmeticReadsItsDestination() {
        val builder = MethodImplementationBuilder(3)
        builder.addInstruction(BuilderInstruction11n(Opcode.CONST_4, 0, 1))
        builder.addInstruction(BuilderInstruction12x(Opcode.ADD_INT_2ADDR, 0, 1))
        builder.addInstruction(BuilderInstruction10x(Opcode.RETURN_VOID))

        val result = analysis(builder)!!
        // `v0 += v1` 同时读 v0：v0 在上一指令之后必须是 live。
        assertTrue(result.liveOut(0)!!.get(0))
        assertTrue(result.liveOut(0)!!.get(1))
    }

    /**
     * `int-to-long v0, v1` 写宽目标 (v0, v1) 的同时读 v1。不能因为 v1 是目标高半
     * 就把这次读取删掉，否则会把活寄存器判死。
     */
    @Test
    fun wideDestinationDoesNotHideAnOverlappingSource() {
        val builder = MethodImplementationBuilder(3)
        builder.addInstruction(BuilderInstruction11n(Opcode.CONST_4, 1, 1))
        builder.addInstruction(BuilderInstruction12x(Opcode.INT_TO_LONG, 0, 1))
        builder.addInstruction(BuilderInstruction10x(Opcode.RETURN_VOID))

        val result = analysis(builder)!!

        assertTrue("v1 被 int-to-long 读取", result.liveOut(0)!!.get(1))
    }
}
