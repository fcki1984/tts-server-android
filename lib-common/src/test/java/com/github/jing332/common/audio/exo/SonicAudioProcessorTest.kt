package com.github.jing332.common.audio.exo

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

@OptIn(UnstableApi::class)
class SonicAudioProcessorTest {

    @Test
    fun flushAndEndOfStreamBeforeConfigureDoNotThrow() {
        val processor = SonicAudioProcessor()
        processor.flush()
        processor.queueEndOfStream()
        processor.reset()
    }

    @Test
    fun configureAndProcessPcm16BitWorksCleanly() {
        val processor = SonicAudioProcessor()
        val format = AudioProcessor.AudioFormat(16000, 1, C.ENCODING_PCM_16BIT)
        val outFormat = processor.configure(format)
        assertEquals(format, outFormat)

        processor.flush()
        processor.speed = 1.0f
        processor.pitch = 1.0f
        processor.volume = 1.0f

        val input = ByteBuffer.allocate(3200).order(ByteOrder.LITTLE_ENDIAN)
        while (input.hasRemaining()) {
            input.putShort(1000)
        }
        input.flip()

        processor.queueInput(input)
        assertEquals(input.limit(), input.position())

        val output = processor.output
        assertTrue(output.remaining() >= 0)
        processor.queueEndOfStream()
    }
}
