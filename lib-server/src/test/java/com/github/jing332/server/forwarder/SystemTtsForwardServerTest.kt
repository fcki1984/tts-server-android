package com.github.jing332.server.forwarder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class SystemTtsForwardServerTest {

    @Test
    fun servesWavAndDeletesTempFileAndHandlesMalformedPercentInUri() {
        val port = ServerSocket(0).use { it.localPort }
        val tempWav = File.createTempFile("tts-forwarder-test-", ".wav")
        tempWav.writeBytes("RIFFtestwavdata".toByteArray())

        val startedLatch = CountDownLatch(1)
        val loggedMessages = mutableListOf<String>()
        val server = SystemTtsForwardServer(
            port = port,
            callback = object : SystemTtsForwardServer.Callback {
                override fun log(level: Int, message: String) {
                    synchronized(loggedMessages) { loggedMessages.add(message) }
                }

                override suspend fun tts(params: TtsParams): File = tempWav

                override suspend fun voices(engine: String): List<Voice> = emptyList()

                override suspend fun engines(): List<Engine> = emptyList()
            }
        )

        try {
            server.start(wait = false, onStarted = { startedLatch.countDown() })
            assertTrue("Server did not start in time", startedLatch.await(10, TimeUnit.SECONDS))

            // 1. /api/tts streams the WAV and deletes temp file
            val ttsConn = URL("http://127.0.0.1:$port/api/tts?text=hello%26world&engine=test")
                .openConnection() as HttpURLConnection
            assertEquals(200, ttsConn.responseCode)
            val body = ttsConn.inputStream.use { it.readBytes() }
            assertEquals("RIFFtestwavdata", String(body))
            ttsConn.disconnect()

            // Wait briefly for server finally block to finish deleting file
            var deleted = false
            for (i in 0 until 20) {
                if (!tempWav.exists()) {
                    deleted = true
                    break
                }
                Thread.sleep(50)
            }
            assertTrue("Temp wav file should be deleted after streaming", deleted)

            // 2. Malformed percent-encoding in URI must not crash the logging interceptor
            val badConn = URL("http://127.0.0.1:$port/api/engines?x=%ZZ")
                .openConnection() as HttpURLConnection
            badConn.responseCode
            badConn.disconnect()
            assertTrue(
                "Logging interceptor should fall back to raw URI on malformed percent sequence",
                synchronized(loggedMessages) { loggedMessages.any { it.contains("/api/engines?x=%ZZ") } }
            )

            // 3. Static index.html serves fixed JS without null.trim() bug or unencoded query params
            val indexConn = URL("http://127.0.0.1:$port/")
                .openConnection() as HttpURLConnection
            assertEquals(200, indexConn.responseCode)
            val html = indexConn.inputStream.bufferedReader().use { it.readText() }
            indexConn.disconnect()
            assertTrue(html.contains("encodeURIComponent(text)"))
            assertTrue(html.contains("!storageSampleText"))
        } finally {
            server.stop()
            if (tempWav.exists()) tempWav.delete()
        }
    }
}
