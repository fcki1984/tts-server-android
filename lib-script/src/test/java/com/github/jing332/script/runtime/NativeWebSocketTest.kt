package com.github.jing332.script.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mozilla.javascript.Context
import org.mozilla.javascript.EcmaError
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class NativeWebSocketTest {

    private fun <T> withScope(block: (Context, org.mozilla.javascript.ScriptableObject) -> T): T {
        val cx = Context.enter()
        return try {
            cx.optimizationLevel = -1
            val scope = cx.initStandardObjects()
            NativeResponse.init(cx, scope, false)
            NativeWebSocket.init(cx, scope, false)
            block(cx, scope)
        } finally {
            Context.exit()
        }
    }

    @Test(expected = EcmaError::class)
    fun constructorWithoutUrlThrowsJsTypeError() {
        withScope { cx, scope ->
            cx.evaluateString(scope, "new Websocket();", "test.js", 1, null)
        }
    }

    @Test
    fun singleArgConstructorAndOptionalCloseArgsDoNotThrow() {
        // Bind and immediately close an ephemeral port to guarantee connection refused locally
        val unusedPort = ServerSocket(0).use { it.localPort }
        withScope { cx, scope ->
            val result = cx.evaluateString(
                scope,
                """
                var ws = new Websocket("ws://127.0.0.1:$unusedPort/test");
                var initialState = ws.readyState;
                ws.close();
                ws.close(1000);
                ws.cancel();
                initialState;
                """.trimIndent(),
                "test.js",
                1,
                null
            )
            assertEquals(NativeWebSocket.WS_CONNECTING, Context.toNumber(result).toInt())
        }
    }

    @Test
    fun multipleInstancesMaintainIndependentStateAndEvents() {
        val unusedPort1 = ServerSocket(0).use { it.localPort }
        val unusedPort2 = ServerSocket(0).use { it.localPort }
        val latch = CountDownLatch(2)

        withScope { cx, scope ->
            scope.put("latch", scope, latch)
            cx.evaluateString(
                scope,
                """
                var errors = [];
                var ws1 = new Websocket("ws://127.0.0.1:$unusedPort1/one");
                var ws2 = new Websocket("ws://127.0.0.1:$unusedPort2/two", { "X-Test": "1" });
                ws1.on("error", function(msg) { errors.push("ws1"); latch.countDown(); });
                ws2.on("error", function(msg) { errors.push("ws2"); latch.countDown(); });
                """.trimIndent(),
                "test.js",
                1,
                null
            )

            assertTrue("Both WebSocket error handlers should fire independently", latch.await(10, TimeUnit.SECONDS))

            val ws1 = scope.get("ws1", scope) as NativeWebSocket
            val ws2 = scope.get("ws2", scope) as NativeWebSocket
            assertNotEquals(ws1.url, ws2.url)
            assertEquals("1", ws2.headers["X-Test"])

            val errorCount = Context.toNumber(
                cx.evaluateString(scope, "errors.length", "test.js", 1, null)
            ).toInt()
            assertEquals(2, errorCount)

            val hasWs1 = Context.toBoolean(
                cx.evaluateString(scope, "errors.indexOf('ws1') >= 0", "test.js", 1, null)
            )
            val hasWs2 = Context.toBoolean(
                cx.evaluateString(scope, "errors.indexOf('ws2') >= 0", "test.js", 1, null)
            )
            assertTrue(hasWs1)
            assertTrue(hasWs2)
        }
    }

    @Test(expected = EcmaError::class)
    fun eventTargetOnRequiresTwoArguments() {
        val unusedPort = ServerSocket(0).use { it.localPort }
        withScope { cx, scope ->
            cx.evaluateString(
                scope,
                """
                var ws = new Websocket("ws://127.0.0.1:$unusedPort/test");
                try {
                    ws.on("open");
                } finally {
                    ws.cancel();
                }
                """.trimIndent(),
                "test.js",
                1,
                null
            )
        }
    }
}
