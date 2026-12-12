package com.freefcc.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Covers the pure integrity gates used by [UpdateChecker.downloadApk]:
 * the ZIP-signature check and the byte-count check, plus
 * [UpdateInfo.isNewerThan]. The network download itself is not tested.
 */
class UpdateCheckerTest {

    private fun apkHeader(): ByteArray = byteArrayOf(0x50, 0x4B, 0x03, 0x04)

    private fun info(version: String) = UpdateInfo(
        version = version,
        title = "v$version",
        changelog = "",
        downloadUrl = "https://example.com/freefcc.apk",
        apkSize = 0L,
        publishedAt = "",
        sha256 = null,
    )

    // ---- hasApkZipSignature ----

    @Test
    fun zipSignature_acceptsPk0304() {
        assertTrue(hasApkZipSignature(apkHeader()))
    }

    @Test
    fun zipSignature_acceptsSignatureWithTrailingBytes() {
        assertTrue(hasApkZipSignature(apkHeader() + byteArrayOf(1, 2, 3)))
    }

    @Test
    fun zipSignature_rejectsHtmlErrorPage() {
        assertFalse(hasApkZipSignature("<htm".toByteArray()))
    }

    @Test
    fun zipSignature_rejectsEmptyAndShortHeaders() {
        assertFalse(hasApkZipSignature(ByteArray(0)))
        assertFalse(hasApkZipSignature(byteArrayOf(0x50)))
        assertFalse(hasApkZipSignature(byteArrayOf(0x50, 0x4B, 0x03)))
    }

    @Test
    fun zipSignature_rejectsWrongLastByte() {
        assertFalse(hasApkZipSignature(byteArrayOf(0x50, 0x4B, 0x03, 0x05)))
    }

    // ---- sizesAcceptable ----

    @Test
    fun sizes_exactMatchWithSha256_accepted() {
        assertTrue(sizesAcceptable(100, contentLength = 100, apkSize = 100, hasSha256 = true))
    }

    @Test
    fun sizes_unknownContentLengthAndApkSize_withSha256_accepted() {
        // No known size to disagree with; the digest check covers integrity.
        assertTrue(sizesAcceptable(100, contentLength = -1, apkSize = 0, hasSha256 = true))
    }

    @Test
    fun sizes_downloadedLessThanContentLength_refused() {
        assertFalse(sizesAcceptable(90, contentLength = 100, apkSize = 100, hasSha256 = true))
    }

    @Test
    fun sizes_downloadedLessThanApkSize_refused() {
        assertFalse(sizesAcceptable(90, contentLength = -1, apkSize = 100, hasSha256 = true))
    }

    @Test
    fun sizes_downloadedMoreThanExpected_refused() {
        assertFalse(sizesAcceptable(110, contentLength = 100, apkSize = 0, hasSha256 = true))
    }

    @Test
    fun sizes_contentLengthDisagreesWithApkSize_refused() {
        // Each known size must equal the byte count, so disagreeing
        // claims can never both pass.
        assertFalse(sizesAcceptable(100, contentLength = 100, apkSize = 101, hasSha256 = true))
    }

    @Test
    fun sizes_noSha256_matchingApkSize_accepted() {
        assertTrue(sizesAcceptable(100, contentLength = -1, apkSize = 100, hasSha256 = false))
        assertTrue(sizesAcceptable(100, contentLength = 100, apkSize = 100, hasSha256 = false))
    }

    @Test
    fun sizes_noSha256_matchingContentLengthOnly_refused() {
        // Content-Length is the same server's claim about the same
        // response; without a digest it is not an independent cross-check.
        assertFalse(sizesAcceptable(100, contentLength = 100, apkSize = 0, hasSha256 = false))
    }

    @Test
    fun sizes_noSha256_noKnownSize_refused() {
        assertFalse(sizesAcceptable(100, contentLength = -1, apkSize = 0, hasSha256 = false))
    }

    @Test
    fun sizes_noSha256_truncatedDownload_refused() {
        assertFalse(sizesAcceptable(90, contentLength = -1, apkSize = 100, hasSha256 = false))
    }

    // ---- isNewerThan ----

    @Test
    fun isNewerThan_higherVersion_true() {
        assertTrue(info("1.6.0").isNewerThan("1.5.0"))
        assertTrue(info("2.0").isNewerThan("1.9.9"))
    }

    @Test
    fun isNewerThan_equalOrLower_false() {
        assertFalse(info("1.6.0").isNewerThan("1.6.0"))
        assertFalse(info("1.5.0").isNewerThan("1.6.0"))
    }

    @Test
    fun isNewerThan_missingComponentsCountAsZero() {
        assertTrue(info("1.6").isNewerThan("1.5.9"))
        assertTrue(info("1.6.1").isNewerThan("1.6"))
        assertFalse(info("1.6").isNewerThan("1.6.0"))
    }

    @Test
    fun isNewerThan_leadingVIgnored() {
        assertTrue(info("1.6.0").isNewerThan("v1.5.0"))
        assertFalse(info("v1.5.0").isNewerThan("1.5.0"))
    }

    @Test
    fun isNewerThan_numericNotLexical() {
        assertTrue(info("1.10").isNewerThan("1.9"))
        assertFalse(info("1.9").isNewerThan("1.10"))
    }

    @Test
    fun isNewerThan_upperCaseVAndSuffixes() {
        assertTrue(info("V1.6.2").isNewerThan("1.6.1"))
        assertFalse(info("V1.6.1").isNewerThan("1.6.1"))
        // A suffix must not drop the segment: 1.7.0-rc1 is 1.7.0, not 1.7.
        assertEquals(listOf(1, 7, 0), UpdateInfo.parseVersion("1.7.0-rc1"))
        assertTrue(info("1.6.10").isNewerThan("1.6.9"))
    }
}
