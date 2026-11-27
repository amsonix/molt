package io.github.amsonix.molt.internal.keep

import com.android.aapt.Resources
import io.github.amsonix.molt.ResourceKeepResource

/**
 * 资源表 keep 校验的公共流程。
 *
 * APK 与 AAB 的差别只有"资源表从哪读"（APK 要先经 aapt2 转 proto，AAB 直接读 `base/resources.pb`），
 * 校验规则与结果类型完全一致，所以放在这里共用。
 *
 * `readTable` 收成 lambda 而不是直接传表：`required` 为空时要跳过读取——
 * 对 APK 来说那意味着不启动 aapt2。
 */
internal object ResourceTableKeepVerifier {

    data class Result(
        val present: List<ResourceKeepResource>,
        val missing: List<ResourceKeepResource>,
    ) {
        val success: Boolean get() = missing.isEmpty()
    }

    fun verify(
        required: List<ResourceKeepResource>,
        readTable: () -> Resources.ResourceTable,
    ): Result {
        if (required.isEmpty()) return Result(emptyList(), emptyList())
        val validation = ResourceTableQualifierValidator.validate(readTable(), required)
        return Result(present = validation.present, missing = validation.missing)
    }
}
