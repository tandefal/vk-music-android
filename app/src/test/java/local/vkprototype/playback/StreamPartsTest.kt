package local.vkprototype.playback

import org.junit.Assert.assertArrayEquals
import org.junit.Test
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class StreamPartsTest {
    @Test fun aesPartsOfHlsDecryptWithTheNamedIvOrTheSequenceNumber() {
        val key = ByteArray(16) { it.toByte() }
        val part = "MPEG-TS bytes of one part of the track".toByteArray()
        fun encrypt(iv: ByteArray) = Cipher.getInstance("AES/CBC/PKCS5Padding").run {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
            doFinal(part)
        }
        // Without an IV in the playlist, Media3 gives the part's sequence number in hex.
        assertArrayEquals(part, hlsCipher(key, "2a").doFinal(encrypt(ByteArray(15) + 42.toByte())))
        // A set top bit makes BigInteger add a sign byte, which must not shift the IV.
        val high = ByteArray(16) { 0xF0.toByte() }
        assertArrayEquals(part, hlsCipher(key, "0x" + "F0".repeat(16)).doFinal(encrypt(high)))
    }
}
