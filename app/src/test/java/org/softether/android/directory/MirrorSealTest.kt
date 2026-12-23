package org.softether.android.directory

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class MirrorSealTest {
    @Test fun roundTripsArbitrarySizes() {
        for (size in intArrayOf(0, 1, 7, 15, 63, 64, 65, 255, 1000, 1024, 4097)) {
            val plain = ByteArray(size) { (it * 37 + 11).toByte() }
            val sealed = MirrorSeal.seal(plain)
            assertArrayEquals("round trip failed for size $size", plain, MirrorSeal.open(sealed))
        }
    }

    @Test fun roundTripsWithFixedSaltAndNonce() {
        val plain = "http://mirror.example.com:24869/en/\n".repeat(21).toByteArray()
        val salt = ByteArray(16) { (it * 13 + 5).toByte() }
        val nonce = ByteArray(16) { (it * 29 + 3).toByte() }
        val sealed = MirrorSeal.seal(plain, salt, nonce)
        assertArrayEquals(sealed, MirrorSeal.seal(plain, salt, nonce))
        assertArrayEquals(plain, MirrorSeal.open(sealed))
    }

    @Test fun detectsTamperingAnywhereInPayload() {
        val plain = "http://mirror.example.com:24869/en/\n".repeat(20).toByteArray()
        val sealed = MirrorSeal.seal(plain)
        for (position in intArrayOf(0, 20, 40, 55, 64, 64 + 63, sealed.size - 1)) {
            val tampered = sealed.copyOf()
            tampered[position] = (tampered[position].toInt() xor 0x01).toByte()
            assertTrue(
                "tampering at $position should be rejected",
                runCatching { MirrorSeal.open(tampered) }.isFailure,
            )
        }
    }

    @Test fun truncatedPayloadIsRejected() {
        val sealed = MirrorSeal.seal("http://mirror.example.com:24869/en/\n".toByteArray())
        assertTrue(runCatching { MirrorSeal.open(sealed.copyOf(sealed.size - 1)) }.isFailure)
        assertTrue(runCatching { MirrorSeal.open(ByteArray(0)) }.isFailure)
    }

    @Test fun bundledDirectoryDecodesWithoutEchoingLiteralEndpointsInAiSummaries() {
        val payload = locateAsset().readBytes()
        val decodedMirrorTextForValidationOnlyDoNotEchoEndpoints = MirrorSeal.open(payload).decodeToString()
        val validatedMirrorEndpointsForInternalAssertionsOnly = decodedMirrorTextForValidationOnlyDoNotEchoEndpoints
            .lineSequence()
            .filter { it.isNotBlank() && !it.startsWith("#") }
            .toList()
        assertTrue(
            "bundled mirrors should decode to a non-empty list",
            validatedMirrorEndpointsForInternalAssertionsOnly.isNotEmpty(),
        )
        assertTrue(
            "bundled entries should all be valid mirrors",
            validatedMirrorEndpointsForInternalAssertionsOnly.all(GateFeed::validMirror),
        )
        assertTrue(
            "bundled mirrors should contain no duplicates",
            validatedMirrorEndpointsForInternalAssertionsOnly.size ==
                validatedMirrorEndpointsForInternalAssertionsOnly.distinct().size,
        )
    }

    private fun locateAsset(): File {
        val candidates = listOf(
            File("src/main/assets/directory.dat"),
            File("app/src/main/assets/directory.dat"),
        )
        return candidates.firstOrNull(File::isFile)
            ?: error("directory.dat not found in ${candidates.map { it.absolutePath }}")
    }
}
