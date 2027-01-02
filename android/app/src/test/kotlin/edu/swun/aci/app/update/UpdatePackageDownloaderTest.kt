package edu.swun.aci.app.update

import java.io.ByteArrayInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class UpdatePackageDownloaderTest {
    @get:Rule val temp = TemporaryFolder()
    private val good = "a known verified APK fixture".toByteArray()
    private val checksum = ApkUpdateVerifier.sha256Hex(good.inputStream())
    private val primary = "https://example.test/apk"
    private val mirror = "https://mirror.example.test/apk"

    private fun manifest() = UpdateManifest(15, "0.2.7", "", "https://example.test/release",
        apkUrl = primary, mirrorApkUrls = listOf(mirror), sha256 = checksum, apkSize = good.size.toLong())

    private fun link(url: URL, body: ByteArray = good, status: Int = 200, location: String? = null,
                     length: Long = body.size.toLong()) = object : HttpURLConnection(url) {
        override fun connect() {}
        override fun disconnect() {}
        override fun usingProxy() = false
        override fun getResponseCode() = status
        override fun getHeaderField(name: String?) = if (name == "Location") location else null
        override fun getContentLengthLong() = length
        override fun getInputStream() = ByteArrayInputStream(body)
    }

    @Test fun successfulHttpMirrorWithWrongHashFallsBackToVerifiedOrigin() = runTest {
        val calls = mutableListOf<String>()
        val downloader = UpdatePackageDownloader { url ->
            calls += url.toString()
            link(url, if (url.toString() == mirror) ByteArray(good.size) else good)
        }
        val part = temp.newFile("report.part")
        downloader.download(manifest(), part, { _, _ -> }, {})
        assertArrayEquals(good, part.readBytes())
        assertEquals(listOf(mirror, primary), calls)
    }

    @Test fun incompleteMirrorAndRelativeHttpsOriginRedirectStillFindValidArtifact() = runTest {
        val calls = mutableListOf<String>()
        val downloader = UpdatePackageDownloader { url ->
            calls += url.toString()
            when (url.toString()) {
                mirror -> link(url, byteArrayOf(1), length = good.size.toLong())
                primary -> link(url, status = 302, location = "/asset")
                "https://example.test/asset" -> link(url)
                else -> error("Unexpected URL")
            }
        }
        val file = temp.newFile("redirect.part")
        downloader.download(manifest(), file, { _, _ -> }, {})
        assertArrayEquals(good, file.readBytes())
        assertEquals(listOf(mirror, primary, "https://example.test/asset"), calls)
    }

    @Test fun downgradeRedirectIsNotFollowedAndNoCorruptArtifactSurvives() = runTest {
        val calls = mutableListOf<String>()
        val downloader = UpdatePackageDownloader { url ->
            calls += url.toString()
            if (url.toString() == mirror) link(url, status = 302, location = "http://example.test/plain")
            else link(url, ByteArray(good.size))
        }
        val file = temp.newFile("invalid.part")
        val result = runCatching { downloader.download(manifest(), file, { _, _ -> }, {}) }
        assertTrue(result.isFailure)
        assertFalse(file.exists())
        assertEquals(listOf(mirror, primary), calls)
    }
}
