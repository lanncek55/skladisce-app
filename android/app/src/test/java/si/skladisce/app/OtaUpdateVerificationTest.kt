package si.skladisce.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import si.skladisce.app.cloud.AppUpdater
import java.io.File

class OtaUpdateVerificationTest {
    @Test
    fun parseUpdateCheckJsonDetectsNewerMandatoryRelease() {
        val json = """
            {
              "ok": true,
              "hasRelease": true,
              "updateAvailable": true,
              "release": {
                "versionCode": 4,
                "versionName": "2.2.0",
                "changelog": "Hitrejše skeniranje",
                "mandatory": true,
                "sha256": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                "sizeBytes": 24000000,
                "fileName": "Skladisce-v2.2.0.apk",
                "uploadedAt": "2026-12-04T20:00:00Z"
              }
            }
        """.trimIndent()

        val res = AppUpdater.parseUpdateCheckJson(json, currentVersionCode = 3)
        assertTrue(res.hasRelease)
        assertTrue(res.updateAvailable)
        assertNotNull(res.release)
        assertEquals(4, res.release!!.versionCode)
        assertEquals("2.2.0", res.release!!.versionName)
        assertTrue(res.release!!.mandatory)
    }

    @Test
    fun parseUpdateCheckJsonRespectsSameOrOlderVersion() {
        val json = """
            {
              "ok": true,
              "hasRelease": true,
              "updateAvailable": true,
              "release": {
                "versionCode": 3,
                "versionName": "2.1.0",
                "changelog": "",
                "mandatory": false,
                "sha256": "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
                "sizeBytes": 1000,
                "fileName": "Skladisce-v2.1.0.apk",
                "uploadedAt": "2026-12-04T20:00:00Z"
              }
            }
        """.trimIndent()

        val res = AppUpdater.parseUpdateCheckJson(json, currentVersionCode = 3)
        assertTrue(res.hasRelease)
        assertFalse(res.updateAvailable)

        val emptyRes = AppUpdater.parseUpdateCheckJson("""{"ok":true,"hasRelease":false}""", currentVersionCode = 3)
        assertFalse(emptyRes.hasRelease)
        assertFalse(emptyRes.updateAvailable)
        assertNull(emptyRes.release)
    }

    @Test
    fun sha256VerificationAcceptsValidAndRejectsCorruptedFile() {
        val tmp = File.createTempFile("ota-test-", ".apk")
        try {
            tmp.writeBytes("SkladisceReleasePayload".toByteArray(Charsets.UTF_8))
            val digest = AppUpdater.computeFileSha256(tmp)
            assertEquals(64, digest.length)
            assertTrue(AppUpdater.verifyFileSha256(tmp, digest.uppercase()))

            // Corrupt file content and ensure check rejects it
            tmp.writeBytes("CorruptedPayload".toByteArray(Charsets.UTF_8))
            assertFalse(AppUpdater.verifyFileSha256(tmp, digest))
            assertFalse(AppUpdater.verifyFileSha256(tmp, "invalid-short-hash"))
        } finally {
            tmp.delete()
        }
    }
}
