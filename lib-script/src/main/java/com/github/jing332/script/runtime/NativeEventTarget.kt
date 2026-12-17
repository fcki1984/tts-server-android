package com.github.jing332.script.runtime

import com.github.jing332.common.utils.firstCharUpperCase
import com.github.jing332.script.withRhinoContext
import io.github.oshai.kotlinlogging.KotlinLogging
import org.mozilla.javascript.BaseFunction
import org.mozilla.javascript.Context
import org.mozilla.javascript.Function
import org.mozilla.javascript.ScriptRuntime
import org.mozilla.javascript.Scriptable
import org.mozilla.javascript.ScriptableObject
import org.mozilla.javascript.Undefined
import java.util.concurrent.ConcurrentHashMap

class NativeEventTarget(val scope: ScriptableObject) {
    companion object {
        val logger = KotlinLogging.logger("NativeEventTarget")
    }

    val functions = ConcurrentHashMap<String, Function>()

    private fun addEventListener(eventName: String, function: Function) {
        functions[eventName] = function
    }

    init {
        install(scope)
    }

    private fun install(scope: ScriptableObject) {
        scope.defineProperty("on", object : BaseFunction() {
            override fun call(
                cx: Context?,
                scope: Scriptable?,
                thisObj: Scriptable?,
                args: Array<out Any>?,
            ): Any {
                if (args == null || args.size < 2) {
                    throw ScriptRuntime.typeError("on() requires eventName and callback arguments")
                }
                val eventName = args[0].toString()
                val function = args[1] as? Function
                    ?: throw ScriptRuntime.typeError("Second argument to on() must be a function")
                addEventListener(eventName, function)

                return Undefined.instance
            }
        }, ScriptableObject.READONLY)

        scope.defineProperty("addEventListener", object : BaseFunction() {
            override fun call(
                cx: Context?,
                scope: Scriptable?,
                thisObj: Scriptable?,
                args: Array<out Any>?,
            ): Any {
                if (args == null || args.size < 2) {
                    throw ScriptRuntime.typeError("addEventListener() requires eventName and callback arguments")
                }
                val eventName = args[0].toString()
                val function = args[1] as? Function
                    ?: throw ScriptRuntime.typeError("Second argument to addEventListener() must be a function")
                addEventListener(eventName, function)
                return Undefined.instance
            }
        }, ScriptableObject.READONLY)
    }

    fun emit(eventName: String, vararg args: Any?) {
        val function =
            functions[eventName] ?: scope.get("on${eventName.firstCharUpperCase()}") as? Function

        withRhinoContext { cx ->
            try {
                function?.call(cx, scope, scope, args)
            } catch (e: Exception) {
                logger.error(e) { "emit error " }

                runCatching {
                    functions["error"]?.apply { call(cx, scope, scope, arrayOf(e)) }
                }
            }
        }
    }
}
