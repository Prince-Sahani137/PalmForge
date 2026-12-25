package dev.aienv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceTest {
    @Test fun bytesFormatReadably() {
        assertEquals("unknown", DeviceFormat.bytes(-1))
        assertEquals("512 B", DeviceFormat.bytes(512))
        assertEquals("1.5 KB", DeviceFormat.bytes(1500))
        assertEquals("2.0 MB", DeviceFormat.bytes(2_000_000))
        assertEquals("3.0 GB", DeviceFormat.bytes(3_000_000_000))
    }

    @Test fun packageNamesAreValidatedBeforeLaunch() {
        assertTrue(DeviceFormat.validPackage("com.termux"))
        assertTrue(DeviceFormat.validPackage("com.example.app_2"))
        assertFalse(DeviceFormat.validPackage(""))
        assertFalse(DeviceFormat.validPackage("single"))
        assertFalse(DeviceFormat.validPackage("com..bad"))
        assertFalse(DeviceFormat.validPackage("com.termux; rm -rf /"))
        assertFalse(DeviceFormat.validPackage("1com.bad"))
    }

    @Test fun apkSummaryAndAndroidLabel() {
        assertEquals("app.apk (1.5 MB)", DeviceFormat.apkSummary("app.apk", 1_500_000))
        assertEquals("Android 15 (API 35)", DeviceFormat.androidLabel("15", 35))
    }
}
