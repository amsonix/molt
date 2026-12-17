package io.github.amsonix.molt

import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.TaskOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipFile

/**
 * R6: R8 / AGP 9 interactions.
 *
 * Both probes are build-level and repeatable without a device. They target the two
 * combinations that were still open in RESEARCH.md §R6:
 *  - library AAR `-applymapping` consumed by an AGP 9.1 app whose R8 now repackages
 *    classes into the unnamed package by default;
 *  - AGP `optimizedResourceShrinking` followed by molt's APK resource name/table rewrite.
 */
class R6InteractionTest {

    private fun supportsR6(agpVersion: String): Boolean {
        val parts = agpVersion.split('.').mapNotNull { it.toIntOrNull() }
        val major = parts.getOrElse(0) { 0 }
        val minor = parts.getOrElse(1) { 0 }
        return major > 9 || (major == 9 && minor >= 1)
    }

    private fun build(context: AgpTestFixture.RunContext, vararg args: String): BuildResult =
        AgpTestFixture.build(
            AgpTestFixture.createRunner(context).withArguments(
                *AgpTestFixture.defaultProbeBuildArgs(*args),
            ),
            context.config,
        )

    private fun appendGradleProperty(root: File, key: String, value: String) {
        val file = File(root, "gradle.properties")
        val prefix = if (file.isFile) file.readText() else ""
        val separator = if (prefix.isEmpty() || prefix.endsWith("\n")) "" else "\n"
        file.writeText("$prefix$separator$key=$value\n")
    }

    private fun readAarClass(aar: File, entryName: String): ByteArray {
        val classesJar = File(aar.parentFile, "${aar.nameWithoutExtension}-classes.jar")
        ZipFile(aar).use { zip ->
            val classesEntry = zip.getEntry("classes.jar")
            assertNotNull("AAR must contain classes.jar: $aar", classesEntry)
            classesEntry!!
            zip.getInputStream(classesEntry).use { input ->
                classesJar.outputStream().use { output -> input.copyTo(output) }
            }
        }
        return ZipFile(classesJar).use { zip ->
            val entry = zip.getEntry(entryName)
            assertNotNull("classes.jar must contain $entryName", entry)
            zip.getInputStream(entry!!).use { it.readBytes() }
        }
    }

    @Test
    fun applyMappingSurvivesAgp91DefaultRepackageclasses() {
        val config = AgpTestFixture.configFromEnvironment()
        val sdk = AgpTestFixture.androidSdk()
        assumeTrue("Android SDK is required (AGP ${config.agpVersion})", sdk.isDirectory)
        assumeTrue("R6 requires AGP >= 9.1 (got ${config.agpVersion})", supportsR6(config.agpVersion))
        val context = AgpTestFixture.newRunContext(config)
        try {
            AgpTestFixture.writeFixture(context, sdk)
            val root = context.projectDir
            val compileSdk = AgpTestFixture.resolveCompileSdk(sdk, config.agpVersion)

            AgpTestFixture.write(
                root,
                "library/build.gradle",
                """
                plugins {
                    id 'com.android.library'
                    id 'io.github.amsonix.molt'
                }
                android {
                    namespace 'fixture.lib'
                    compileSdk $compileSdk
                    defaultConfig { minSdk 23 }
                    buildTypes {
                        release {
                            minifyEnabled false
                            proguardFiles 'proguard-rules.pro'
                        }
                    }
                }
                group = 'com.acme.sdk'
                version = '1.0.0'
                molt {
                    seed.set(7)
                    componentRename.enabled.set(false)
                    viewRename.enabled.set(false)
                    componentRename.excludePatterns.set(['fixture.lib.LibraryActivity'])
                    viewRename.excludePatterns.set(['fixture.lib.LibraryActivity'])
                    junkCode.enabled.set(false)
                    stringEncrypt.enabled.set(false)
                    assetsEncrypt.enabled.set(false)
                    assetsProtect.enabled.set(false)
                    resourceObfuscate.enabled.set(false)
                    aarPackage {
                        mode.set('merge')
                        minifyEnabled.set(true)
                        if (project.hasProperty('r6Mapping')) {
                            mappingFile.set(file(project.property('r6Mapping')))
                        }
                    }
                }
                """.trimIndent(),
            )
            AgpTestFixture.write(
                root,
                "library/proguard-rules.pro",
                "-keep,allowobfuscation class fixture.lib.LibraryActivity { *; }\n",
            )
            AgpTestFixture.write(
                root,
                "library/src/main/java/fixture/lib/LibraryActivity.java",
                """
                package fixture.lib;

                public class LibraryActivity extends android.app.Activity {
                    private static int seed;

                    public LibraryActivity() {
                        seed = r6ProbeSeed(7);
                    }

                    private int r6ProbeSeed(int value) {
                        android.util.Log.d("molt-r6", "seed=" + value);
                        return value * 31 + seed;
                    }
                }
                """.trimIndent(),
            )
            AgpTestFixture.write(
                root,
                "library/src/main/res/values/r6_lib.xml",
                """<resources><string name="r6_lib_title">R6 library probe</string></resources>""",
            )

            val first = build(context, ":library:moltAarPackageRelease")
            assertEquals(
                TaskOutcome.SUCCESS,
                first.task(":library:moltAarPackageRelease")?.outcome,
            )
            val mappingFile = File(root, "library/build/molt-aar/release/r8-mapping.txt")
            assertTrue("AAR package mapping should exist: $mappingFile", mappingFile.isFile)
            val originalMapping = mappingFile.readText()
            val methodLine = originalMapping.lineSequence().firstOrNull { it.contains("r6ProbeSeed(") }
            assertNotNull(
                "AAR mapping must contain the private method; mapping head:\n" +
                    originalMapping.lineSequence().take(40).joinToString("\n"),
                methodLine,
            )
            val sentinel = "moltpinnedr6probe"
            val pinnedLine = methodLine!!.substringBeforeLast("->").trimEnd() + " -> $sentinel"
            val pinnedMapping = File(root, "r6-pinned-mapping.txt")
            pinnedMapping.writeText(originalMapping.replace(methodLine, pinnedLine))

            val second = build(
                context,
                ":library:moltAarPackageRelease",
                "-Pr6Mapping=${pinnedMapping.absolutePath}",
            )
            assertEquals(
                TaskOutcome.SUCCESS,
                second.task(":library:moltAarPackageRelease")?.outcome,
            )
            val aar = File(root, "library/build/molt-aar/release/library-1.0.0.aar")
            assertTrue("AAR should exist: $aar", aar.isFile)
            val classBytes = readAarClass(aar, "fixture/lib/LibraryActivity.class")
            assertTrue(
                "-applymapping must pin the private method to the sentinel",
                String(classBytes, Charsets.ISO_8859_1).contains(sentinel),
            )

            // Consume the packaged AAR from an app built with AGP 9.1's default DEX
            // repackaging. The app's own R8 must be able to consume the pinned library.
            val appLibs = File(root, "app/libs").apply { mkdirs() }
            aar.copyTo(File(appLibs, aar.name), overwrite = true)
            val appGradle = File(root, "app/build.gradle")
            val appGradleText = appGradle.readText().replace(
                "implementation project(':library')",
                "implementation files('libs/library-1.0.0.aar')",
            ) + "\n\nandroid { buildTypes { release { signingConfig signingConfigs.debug } } }\n"
            appGradle.writeText(appGradleText)
            AgpTestFixture.write(
                root,
                "app/src/main/java/fixture/app/RepackageProbe.java",
                """
                package fixture.app;

                public final class RepackageProbe {
                    public int value() {
                        return 7;
                    }
                }
                """.trimIndent(),
            )
            File(root, "app/proguard-rules.pro").appendText(
                "\n-keep,allowobfuscation class fixture.app.RepackageProbe { *; }\n",
            )

            val appResult = build(context, ":app:assembleGoogleRelease")
            assertEquals(TaskOutcome.SUCCESS, appResult.task(":app:assembleGoogleRelease")?.outcome)
            val appMapping = File(root, "app/build/outputs/mapping/googleRelease/mapping.txt")
            assertTrue("app R8 mapping should exist: $appMapping", appMapping.isFile)
            val repackageLine = appMapping.readLines()
                .firstOrNull { it.startsWith("fixture.app.RepackageProbe -> ") }
            assertNotNull(
                "app mapping should contain RepackageProbe; head:\n" +
                    appMapping.readLines().take(20).joinToString("\n"),
                repackageLine,
            )
            val target = repackageLine!!.substringAfter("->").substringBefore(":").trim()
            assertFalse(
                "AGP 9.1 default repackageclasses should move unkept-package names to the " +
                    "default package; mapping line=$repackageLine",
                target.contains('.'),
            )
        } finally {
            AgpTestFixture.cleanup(context)
        }
    }

    @Test
    fun optimizedResourceShrinkingKeepsResourceObfuscation() {
        val config = AgpTestFixture.configFromEnvironment()
        val sdk = AgpTestFixture.androidSdk()
        assumeTrue("Android SDK is required (AGP ${config.agpVersion})", sdk.isDirectory)
        assumeTrue("R6 requires AGP >= 9.1 (got ${config.agpVersion})", supportsR6(config.agpVersion))
        val context = AgpTestFixture.newRunContext(config)
        try {
            AgpTestFixture.writeFixture(context, sdk)
            val root = context.projectDir
            AgpTestFixture.writeLauncherActivity(root)
            AgpTestFixture.write(
                root,
                "app/src/main/java/fixture/app/MainActivity.java",
                """
                package fixture.app;

                public class MainActivity extends android.app.Activity {
                    @Override
                    protected void onCreate(android.os.Bundle savedInstanceState) {
                        super.onCreate(savedInstanceState);
                        setContentView(R.layout.base);
                        android.util.Log.i("molt-r6", getString(R.string.r6_keep_me));
                    }
                }
                """.trimIndent(),
            )
            AgpTestFixture.write(
                root,
                "app/src/main/AndroidManifest.xml",
                """
                <manifest xmlns:android="http://schemas.android.com/apk/res/android">
                    <application android:label="@string/r6_keep_me">
                        <activity android:name=".MainActivity" android:exported="true">
                            <intent-filter>
                                <action android:name="android.intent.action.MAIN" />
                                <category android:name="android.intent.category.LAUNCHER" />
                            </intent-filter>
                        </activity>
                    </application>
                </manifest>
                """.trimIndent(),
            )
            AgpTestFixture.write(
                root,
                "app/src/main/res/values/r6_strings.xml",
                """
                <resources>
                    <string name="r6_keep_me">molt-r6-keep</string>
                    <string name="r6_unused">molt-r6-unused</string>
                </resources>
                """.trimIndent(),
            )

            val appGradle = File(root, "app/build.gradle")
            var text = appGradle.readText()
            text = text.replace(
                "minifyEnabled true",
                "minifyEnabled true\n                        shrinkResources true",
            )
            text = text.replace(
                "bundleResourceObfuscate.enabled.set(false)",
                "bundleResourceObfuscate.enabled.set(true)",
            )
            text = text.replace(
                "bundleResourceObfuscate.obfuscateApk.set(false)",
                "bundleResourceObfuscate.obfuscateApk.set(true)",
            )
            text += "\n\nandroid { buildTypes { release { signingConfig signingConfigs.debug } } }\n"
            appGradle.writeText(text)
            // Explicitly opt into the AGP 9.0+ optimized resource shrinking pipeline so the
            // probe keeps testing the combination even if an AGP default changes.
            appendGradleProperty(root, "android.r8.optimizedResourceShrinking", "true")

            val result = build(context, ":app:assembleGoogleRelease")
            assertEquals(TaskOutcome.SUCCESS, result.task(":app:assembleGoogleRelease")?.outcome)
            assertEquals(
                TaskOutcome.SUCCESS,
                result.task(":app:moltObfuscateTransformApkGoogleRelease")?.outcome,
            )
            val apk = AgpTestFixture.findReleaseApk(root, config.agpVersion)
            assertNotNull(
                "transformed APK missing; " +
                    AgpTestFixture.describeApkSearchPaths(root, config.agpVersion),
                apk,
            )
            val mapping = File(root, "build/molt/googleRelease/apk-resource/resources-mapping.txt")
            assertTrue("APK resource mapping should exist: $mapping", mapping.isFile)
            val mappingText = mapping.readText()
            assertTrue("APK resource mapping must not be empty", mappingText.isNotBlank())
            val kept = mappingText.lineSequence().firstOrNull { it.contains("string/r6_keep_me") }
            assertNotNull("referenced string should be in the obfuscation mapping", kept)
            val renamed = kept!!.substringAfter("->").trim()
            assertTrue(
                "referenced string must be renamed (mapping line: $kept)",
                renamed.isNotEmpty() && !renamed.contains("r6_keep_me"),
            )
            assertFalse(
                "unused string should be removed by resource shrinking; mapping: $mapping",
                mappingText.contains("r6_unused"),
            )
        } finally {
            AgpTestFixture.cleanup(context)
        }
    }
}
