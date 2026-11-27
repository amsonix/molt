package io.github.amsonix.molt.internal.keep

import com.android.aapt.Resources
import io.github.amsonix.molt.ResourceKeepResource
import io.github.amsonix.molt.ResourceKeepStaticBaseline
import java.io.File
import java.util.zip.ZipFile

/** 直接校验混淆后 AAB 的 base/resources.pb，不生成中间 APK set。 */
internal object AabResourceKeepVerifier {

    fun verify(
        aabFile: File,
        required: List<ResourceKeepResource> = ResourceKeepStaticBaseline.artifactVerifyRequired,
    ): ResourceTableKeepVerifier.Result {
        require(aabFile.isFile) { "AAB not found: ${aabFile.path}" }
        return ResourceTableKeepVerifier.verify(required) { readResourceTable(aabFile) }
    }

    fun readResourceTable(aabFile: File): Resources.ResourceTable =
        ZipFile(aabFile).use { zip ->
            val entry = zip.getEntry(BASE_RESOURCE_TABLE_PATH)
                ?: error("AAB missing $BASE_RESOURCE_TABLE_PATH: ${aabFile.path}")
            zip.getInputStream(entry).use { input ->
                Resources.ResourceTable.parseFrom(input)
            }
        }

    private const val BASE_RESOURCE_TABLE_PATH = "base/resources.pb"
}
