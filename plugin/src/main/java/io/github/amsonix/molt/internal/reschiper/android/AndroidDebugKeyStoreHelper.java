package io.github.amsonix.molt.internal.reschiper.android;

import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.nio.file.Path;

/**
 * Helper class for managing the Android debug keystore and its configurations.
 */
public class AndroidDebugKeyStoreHelper {

    public static final String DEFAULT_PASSWORD = "android";
    public static final String DEFAULT_ALIAS = "AndroidDebugKey";

    /**
     * Retrieves the debug signing configuration for Android.
     *
     * @return The debug signing configuration as a {@link JarSigner.Signature} object, or null if the keystore is not found.
     */
    public static @Nullable JarSigner.Signature debugSigningConfig() {
        String debugKeystoreLocation = defaultDebugKeystoreLocation();
        if (debugKeystoreLocation == null || !new File(debugKeystoreLocation).exists())
            return null;
        return new JarSigner.Signature(
                Path.of(debugKeystoreLocation),
                DEFAULT_PASSWORD,
                DEFAULT_ALIAS,
                DEFAULT_PASSWORD
        );
    }

    /**
     * Returns the location of the default debug keystore.
     *
     * @return The location of the default debug keystore, or null if an error occurs.
     */
    private static @Nullable String defaultDebugKeystoreLocation() {
        try {
            String folder = AndroidLocation.getFolder();
            return folder + "debug.keystore";
        } catch (AndroidLocation.AndroidLocationException e) {
            // 原来是 logger.log(SEVERE) 后返回 null —— JUL 在 Gradle 里不可见，
            // 于是"拿不到 debug keystore"会退化成后续某处的空指针，且没有任何线索。
            // 改成抛出带原因的异常：构建失败但能定位。
            throw new IllegalStateException(
                    "molt: 无法定位 Android debug keystore 目录（aarPackage 需要它给 AAB 签名）。"
                            + " 原因: " + e.getMessage(),
                    e
            );
        }
    }
}
