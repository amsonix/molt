package io.github.amsonix.molt.internal.bundle

/**
 * 生成 `res/raw` 的运行期解密类 `RawAssets`（P0 第 3/3 步）。
 *
 * 生成的类与 [RawAssetCodec] 使用**同一套格式**（`MAGIC(8) + KEY(4) + XOR`）。
 * 之所以不用 `FogAssets.open(String path)`：那条路需要路径，而 `openRawResource(int)`
 * 只给得到资源 id，路径在编译期还不存在。
 *
 * 运行时行为：
 * - 探测前 12 字节；命中 MAGIC → 用头部 KEY 解密剩余字节
 * - 未命中 → `reset()` 后原样返回（明文文件行为不变）
 */
internal object RawAssetsSource {

    fun className(): String = "RawAssets"

    fun descriptor(packagePrefix: String): String = "L${packagePrefix.replace('.', '/')}/${className()};"

    fun buildSource(packagePrefix: String): String {
        val magic = RawAssetCodec.MAGIC.joinToString(", ") { "(byte) 0x${"%02X".format(it.toInt() and 0xFF)}" }
        return """
            package $packagePrefix;

            /**
             * 由 molt 生成：res/raw 的运行期解密入口。
             *
             * 调用点已被改写成 RawAssets.open(res, id)（或两参 overload），所以这里的每一次
             * 调用都对应一个原本的 Resources.openRawResource(...)。
             */
            public final class ${className()} {

                private static final byte[] MAGIC = { $magic };
                private static final int HEADER_SIZE = ${RawAssetCodec.HEADER_SIZE};

                private ${className()}() {
                }

                public static java.io.InputStream open(android.content.res.Resources res, int id)
                        throws java.io.IOException {
                    java.io.InputStream raw = res.openRawResource(id);
                    java.io.BufferedInputStream in = new java.io.BufferedInputStream(raw, 4096);
                    in.mark(HEADER_SIZE + 1);
                    byte[] header = new byte[HEADER_SIZE];
                    int read = 0;
                    while (read < HEADER_SIZE) {
                        int n = in.read(header, read, HEADER_SIZE - read);
                        if (n < 0) break;
                        read += n;
                    }
                    boolean matched = read == HEADER_SIZE;
                    if (matched) {
                        for (int i = 0; i < MAGIC.length; i++) {
                            if (header[i] != MAGIC[i]) {
                                matched = false;
                                break;
                            }
                        }
                    }
                    if (!matched) {
                        in.reset();
                        return in;
                    }
                    int key = ((header[8] & 0xFF) << 24)
                            | ((header[9] & 0xFF) << 16)
                            | ((header[10] & 0xFF) << 8)
                            | (header[11] & 0xFF);
                    java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                    byte[] buffer = new byte[4096];
                    int index = 0;
                    int n;
                    while ((n = in.read(buffer)) > 0) {
                        for (int i = 0; i < n; i++) {
                            int pos = index + i;
                            buffer[i] = (byte) (buffer[i] ^ (${RawAssetCodec.JAVA_KEYSTREAM.replace("i", "pos")}));
                        }
                        index += n;
                        out.write(buffer, 0, n);
                    }
                    in.close();
                    return new java.io.ByteArrayInputStream(out.toByteArray());
                }

                /**
                 * TypedValue 形态：先让 framework 自己填好 outValue，再走单参解密路径。
                 * 为了保持它原本的填充契约，原始流会被打开一次后关闭；该形态很少见，
                 * 且 RawAssets.open 只探测头部，代价可接受。
                 */
                public static java.io.InputStream open(android.content.res.Resources res, int id,
                        android.util.TypedValue outValue) throws java.io.IOException {
                    java.io.InputStream original = res.openRawResource(id, outValue);
                    try {
                        original.close();
                    } catch (java.io.IOException ignored) {
                    }
                    return open(res, id);
                }
            }
        """.trimIndent()
    }
}
