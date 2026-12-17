package com.github.jing332.script.runtime

import com.github.jing332.script.toNativeArrayBuffer
import com.github.jing332.script.withRhinoContext
import io.github.oshai.kotlinlogging.KotlinLogging
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.mozilla.javascript.Context
import org.mozilla.javascript.IdFunctionObject
import org.mozilla.javascript.IdScriptableObject
import org.mozilla.javascript.ScriptRuntime
import org.mozilla.javascript.Scriptable
import org.mozilla.javascript.ScriptableObject
import org.mozilla.javascript.Undefined
import org.mozilla.javascript.annotations.JSConstructor
import org.mozilla.javascript.typedarrays.NativeArrayBuffer
import org.mozilla.javascript.typedarrays.NativeBuffer
import org.mozilla.javascript.typedarrays.NativeUint8Array
import java.util.concurrent.TimeUnit

class NativeWebSocket constructor(
    val url: String = "",
    val headers: Map<String, String> = emptyMap(),
) : IdScriptableObject() {
    constructor() : this("")

    companion object {
        val logger = KotlinLogging.logger("NativeWebSocket")
        const val CLASS_NAME = "Websocket"

        const val Id_constructor = 1
        const val Id_send = 2
        const val Id_close = 3
        const val Id_cancel = 4
        const val MAX_PROTOTYPE_ID = Id_cancel

        const val WEBSOCKET_TAG = "Websocket"

        const val WS_CONNECTING = 0
        const val WS_OPEN = 1
        const val WS_CLOSING = 2
        const val WS_CLOSED = 3

        @JvmStatic
        fun init(cx: Context, scope: Scriptable?, sealed: Boolean) {
            val obj = NativeWebSocket()
            obj.exportAsJSClass(MAX_PROTOTYPE_ID, scope, sealed)
        }

        private val client by lazy {
            OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .writeTimeout(15, TimeUnit.SECONDS)
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .build()
        }
    }

    @Volatile
    private var readyState: Int = WS_CLOSED

    @Volatile
    private var ws: WebSocket? = null
    private lateinit var event: NativeEventTarget

    override fun getClassName(): String = CLASS_NAME

    override fun fillConstructorProperties(ctor: IdFunctionObject?) {
        ctor?.apply {
            defineProperty("CONNECTING", WS_CONNECTING, ScriptableObject.READONLY)
            defineProperty("OPEN", WS_OPEN, ScriptableObject.READONLY)
            defineProperty("CLOSING", WS_CLOSING, ScriptableObject.READONLY)
            defineProperty("CLOSED", WS_CLOSED, ScriptableObject.READONLY)
        }

        super.fillConstructorProperties(ctor)
    }

    override fun initPrototypeId(id: Int) {
        var s = ""
        var arity = 0
        when (id) {
            Id_constructor -> {
                arity = 1
                s = "constructor"
            }

            Id_send -> {
                arity = 1
                s = "send"
            }

            Id_close -> {
                arity = 2
                s = "close"
            }

            Id_cancel -> {
                arity = 0
                s = "cancel"
            }
        }
        initPrototypeMethod(WEBSOCKET_TAG, id, s, arity)
    }

    override fun findPrototypeId(name: String?): Int {
        return when (name) {
            "constructor" -> Id_constructor
            "send" -> Id_send
            "close" -> Id_close
            "cancel" -> Id_cancel
            else -> 0
        }
    }

    private fun sendBytes(bytes: ByteArray): Boolean {
        logger.trace { "send binary message: ${bytes.size} bytes" }
        return ws?.send(bytes.toByteString()) == true
    }

    override fun execIdCall(
        f: IdFunctionObject,
        cx: Context,
        scope: Scriptable,
        thisObj: Scriptable?,
        args: Array<out Any>?,
    ): Any {
        if (!f.hasTag(WEBSOCKET_TAG)) {
            return super.execIdCall(f, cx, scope, thisObj, args)
        }
        when (f.methodId()) {
            Id_constructor -> {
                return js_constructor(cx, scope, args)
            }

            Id_send -> {
                val target = thisObj as? NativeWebSocket
                    ?: throw ScriptRuntime.typeError("Invalid Websocket receiver")
                if (args.isNullOrEmpty()) return false
                when (val arg0 = args[0]) {
                    is CharSequence -> {
                        val text = arg0.toString()
                        logger.trace { "send text message: $text" }
                        return target.ws?.send(text) == true
                    }

                    is ByteArray -> {
                        return target.sendBytes(arg0)
                    }

                    is NativeUint8Array -> {
                        val backing = arg0.buffer.buffer
                        val offset = arg0.byteOffset.coerceIn(0, backing.size)
                        val end = (offset + arg0.byteLength).coerceIn(offset, backing.size)
                        return target.sendBytes(backing.copyOfRange(offset, end))
                    }

                    is NativeArrayBuffer -> {
                        return target.sendBytes(arg0.buffer)
                    }
                }
            }

            Id_close -> {
                val target = thisObj as? NativeWebSocket
                    ?: throw ScriptRuntime.typeError("Invalid Websocket receiver")
                val code = if (!args.isNullOrEmpty() && args[0] != Undefined.instance) {
                    ScriptRuntime.toInt32(args[0])
                } else {
                    1000
                }
                val reason = if (args != null && args.size > 1 && args[1] != Undefined.instance) {
                    ScriptRuntime.toString(args[1])
                } else {
                    null
                }
                logger.trace { "closing: $code, $reason" }
                return target.ws?.close(code, reason) ?: false
            }

            Id_cancel -> {
                val target = thisObj as? NativeWebSocket
                    ?: throw ScriptRuntime.typeError("Invalid Websocket receiver")
                target.ws?.cancel()
                return Undefined.instance
            }
        }

        return super.execIdCall(f, cx, scope, thisObj, args)
    }

    @JSConstructor
    private fun js_constructor(
        cx: Context,
        scope: Scriptable,
        args: Array<out Any>?,
    ): Any {
        if (args.isNullOrEmpty() || args[0] == Undefined.instance) {
            throw ScriptRuntime.typeError("Websocket requires a url argument")
        }
        val url = ScriptRuntime.toString(args[0])
        val rawHeaders = args.getOrNull(1) as? Map<*, *>
        val headerMap = buildMap {
            rawHeaders?.forEach { (k, v) ->
                if (k != null && v != null) put(k.toString(), v.toString())
            }
        }
        val obj = NativeWebSocket(url, headerMap)
        obj.readyState = WS_CONNECTING
        obj.defineProperty(
            "readyState",
            obj::readyState,
            null,
            ScriptableObject.READONLY
        )
        obj.event = NativeEventTarget(obj)

        val req = Request.Builder().url(url).apply {
            for (header in headerMap) {
                addHeader(header.key, header.value)
            }
        }.build()

        logger.trace { "connecting to $url" }
        obj.ws = client.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                obj.readyState = WS_OPEN
                val res = runCatching {
                    withRhinoContext { NativeResponse.of(it, scope, response) }
                }.getOrNull()
                obj.event.emit("open", res)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                obj.event.emit("message", text)
                obj.event.emit("text", text)
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                val buffer =
                    withRhinoContext {
                        NativeBuffer.of(
                            it,
                            scope,
                            bytes.toByteArray().toNativeArrayBuffer(it, scope)
                        )
                    }

                obj.event.emit("message", buffer)
                obj.event.emit("binary", buffer)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                obj.readyState = WS_CLOSING
                webSocket.close(code, reason)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                obj.readyState = WS_CLOSED
                obj.event.emit("close", code, reason)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                obj.readyState = WS_CLOSED
                val res = runCatching {
                    withRhinoContext { NativeResponse.of(it, scope, response) }
                }.getOrNull()
                obj.event.emit("error", t.message ?: "", res)
            }
        })

        return obj
    }
}
