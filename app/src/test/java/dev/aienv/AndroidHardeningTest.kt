package dev.aienv

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regression checks for release/manifest/network hardening that can be verified on the JVM. */
class AndroidHardeningTest {
    private fun projectFile(relative: String): File =
        listOf(File(relative), File("app/$relative")).firstOrNull { it.isFile }
            ?: error("Missing project file: $relative")

    @Test fun releaseBuildEnablesShrinkingNonDebuggableAndReleaseLint() {
        val gradle = projectFile("build.gradle.kts").readText()
        assertTrue(gradle.contains("isMinifyEnabled = true"))
        assertTrue(gradle.contains("isShrinkResources = true"))
        assertTrue(gradle.contains("isDebuggable = false"))
        assertTrue(gradle.contains("isJniDebuggable = false"))
        assertTrue(gradle.contains("proguardFiles(getDefaultProguardFile(\"proguard-android-optimize.txt\"), \"proguard-rules.pro\")"))
        assertTrue(gradle.contains("checkReleaseBuilds = true"))
        assertTrue(gradle.contains("abortOnError = true"))
        assertFalse(gradle.contains("checkReleaseBuilds = false"))
        // Signing still comes only from environment variables, never checked-in files.
        assertTrue(gradle.contains("PALMFORGE_KEYSTORE"))
        assertFalse(gradle.contains("storePassword = \""))
    }

    @Test fun manifestExportsOnlyLauncherBlocksCleartextAndBackups() {
        val manifest = projectFile("src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android:allowBackup=\"false\""))
        assertTrue(manifest.contains("android:fullBackupContent=\"@xml/backup_rules\""))
        assertTrue(manifest.contains("android:dataExtractionRules=\"@xml/data_extraction_rules\""))
        assertTrue(manifest.contains("android:usesCleartextTraffic=\"false\""))
        assertTrue(manifest.contains("android:networkSecurityConfig=\"@xml/net\""))
        // MainActivity is the only exported component, for the launcher intent-filter.
        val exported = Regex("android:exported=\"true\"").findAll(manifest).count()
        assertTrue(exported == 1)
        val activity = Regex("<activity[^>]*>").find(manifest)?.value.orEmpty()
        assertTrue(activity.contains("android:name=\".MainActivity\""))
        assertTrue(activity.contains("android:exported=\"true\""))
        for (receiver in listOf("TermuxResult", "InstallResult", "ServerExit")) {
            val tag = Regex("<receiver[^>]*android:name=\"\\.$receiver\"[^>]*>").find(manifest)?.value.orEmpty()
            assertTrue("receiver $receiver must be declared", tag.isNotEmpty())
            assertTrue("receiver $receiver must not be exported", tag.contains("android:exported=\"false\""))
        }
        // No WebView or FileProvider is declared, so there is no browser bridge or shared provider.
        assertFalse(manifest.contains("WebView"))
        assertFalse(manifest.contains("<provider"))
    }

    @Test fun networkSecurityConfigOnlyAllowsLoopbackCleartext() {
        val net = projectFile("src/main/res/xml/net.xml").readText()
        assertTrue(net.contains("<base-config cleartextTrafficPermitted=\"false\">"))
        assertTrue(net.contains("<domain includeSubdomains=\"false\">127.0.0.1</domain>"))
        assertTrue(net.contains("<domain-config cleartextTrafficPermitted=\"true\">"))
        // Only 127.0.0.1 gets a cleartext exception.
        val domains = Regex("<domain[^>]*>([^<]+)</domain>").findAll(net).map { it.groupValues[1] }.toList()
        assertTrue(domains == listOf("127.0.0.1"))
        assertFalse(net.contains("localhost"))
        // Backup rules exclude every data domain on both backup and device transfer.
        val rules = projectFile("src/main/res/xml/data_extraction_rules.xml").readText()
        assertTrue(rules.contains("<cloud-backup disableIfNoEncryptionCapabilities=\"true\">"))
        assertTrue(rules.contains("<device-transfer>"))
        for (domain in listOf("root", "file", "database", "sharedpref", "external")) {
            assertTrue("missing backup exclusion for $domain", rules.contains("<exclude domain=\"$domain\" path=\".\"/>"))
        }
    }
}
