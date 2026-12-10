package com.metrolist.music.recognition

import com.metrolist.music.core.toByteArrayLe
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class ShazamSignatureGoldenTest {
    // 13 s of 44.1 kHz mono: three triangle tones that hop every 250 ms plus noise, integer math only
    // so the input is identical on every platform.
    private fun syntheticPcm(): ByteArray {
        val rate = 44_100
        val freqs = IntArray(3)
        var seed = 12345
        fun next(): Int {
            seed = seed * 1103515245 + 12345
            return seed ushr 16
        }
        return ShortArray(rate * 13) { i ->
            if (i % (rate / 4) == 0) for (k in freqs.indices) freqs[k] = 300 + next() % 4000
            var sample = next() % 512 - 256
            for (f in freqs) {
                val phase = (i.toLong() * f * 65536 / rate).toInt() and 0xFFFF
                sample += (abs(phase - 32768) - 16384) / 3
            }
            sample.toShort()
        }.toByteArrayLe()
    }

    @Test
    fun resampleAndSignatureMatchGolden() = runBlocking {
        val resampled = AudioResampler.resample(DecodedAudio(syntheticPcm(), 1, 44_100, 2), 16_000).getOrThrow()
        assertEquals(416_000, resampled.data.size)
        assertEquals(GOLDEN, VibraSignature.fromI16(resampled.data))
    }
}

// Captured from the JVM generator (java.nio/java.util.zip/android.util.Base64) before it moved to common code.
private const val GOLDEN = "data:audio/vnd.shazam.sig;base64," +
    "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"
