package com.white.engine.v8

import com.eclipsesource.v8.JavaCallback
import com.eclipsesource.v8.V8
import com.eclipsesource.v8.V8Array
import com.eclipsesource.v8.V8Object
import com.eclipsesource.v8.V8ResultUndefined
import com.eclipsesource.v8.V8Value
import com.eclipsesource.v8.utils.V8ObjectUtils

/**
 * T88: V8 引擎适配器 — 把 J2V8 (V8 13.9, 真 JIT) 包装成 QuickJS wrapper 的 API 形状。
 *
 * 目的: WhiteEngine.kt 的 LogicHost 一行逻辑不改, 只换 import 即从 QuickJS(无 JIT)
 *       切到 V8(TurboFan JIT)。作者 JS (game.js/white-engine.js/shim.js) 完全不碰。
 *
 * 语义对齐点 (已用 desktop J2V8 4.8.0 实测 10/10 通过):
 *  · Proxy get/apply trap      — V8 原生完整支持 (QuickJS 上作者加了保险丝降级)
 *  · Promise 微任务            — V8 在每次脚本求值后自动泵, 无需 executePendingJob
 *  · Java 回调双向 / 对象绑定  — registerJavaMethod (DIRECT/LATCH_RET/GL_QUEUE 三模式不变)
 *  · 动态 script 注入 / JSON   — executeScript / JSON.parse 原样可用
 *
 * 线程: V8 单线程, runtime 在逻辑线程 (logicHandler) 创建/访问/释放 — 与 QuickJS 一致。
 */

/** 对应 QuickJS 的 JSCallFunction: JS 侧调用 Kotlin 桥方法的回调 */
fun interface JSCallFunction {
    fun call(vararg args: Any?): Any?
}

/** 对应 QuickJS 的 JSObject: 包装 V8Object, 挂桥方法 / 属性 */
class JSObject internal constructor(internal val v8obj: V8Object, internal val ctx: QuickJSContext) {

    /** 挂 JS 属性: 函数回调 / 子对象 / 基本类型 */
    fun setProperty(name: String, value: Any?) {
        when (value) {
            is JSCallFunction -> {
                v8obj.registerJavaMethod(object : JavaCallback {
                    override fun invoke(receiver: V8Object, parameters: V8Array): Any? {
                        val argc = parameters.length()
                        val args = arrayOfNulls<Any?>(argc)
                        for (i in 0 until argc) args[i] = fromV8(parameters.get(i))
                        return value.call(*args)
                    }
                }, name)
            }
            is JSObject -> v8obj.add(name, value.v8obj)
            is V8Value -> v8obj.add(name, value)
            is Int -> v8obj.add(name, value)
            is Double -> v8obj.add(name, value)
            is Boolean -> v8obj.add(name, value)
            is String -> v8obj.add(name, value)
            else -> v8obj.add(name, value?.toString() ?: "")
        }
    }

    /** 读 JS 属性 (bindGlBatch 用 getProperty("__gl") 取已挂对象; 日志用 getProperty(name) 验挂) */
    fun getProperty(name: String): Any? = try {
        val v = v8obj.get(name)
        if (v is V8Value) toKotlin(v) else v
    } catch (e: Throwable) { null }

    /** V8 值 → Kotlin (数字/布尔/字符串直返; 对象数组转 Map/List 串, 不留 V8Value 引用) */
    internal fun toKotlin(v: V8Value): Any? = try {
        when (v) {
            is V8Object -> V8ObjectUtils.toMap(v).toString()
            is V8Array -> V8ObjectUtils.toList(v).toString()
            else -> v.toString()
        }
    } catch (e: Throwable) { null } finally {
        try { v.release() } catch (ignored: Throwable) {}
    }

    /** JS 值 → Kotlin (V8Array.get 已解包成基本类型; 残留 V8Value 转串) */
    private fun fromV8(v: Any?): Any? = when (v) {
        is V8Value -> toKotlin(v)
        else -> v
    }
}

/** 对应 QuickJS 的 QuickJSContext: 全局 evaluate / 对象绑定 / 释放 */
class QuickJSContext internal constructor(private val v8: V8) {

    companion object {
        /** 创建 V8 runtime (对应 QuickJSContext.create()) */
        fun create(): QuickJSContext = QuickJSContext(V8.createV8Runtime())

        /** V8Eval 打点走 FileLogger — 同步直写, native 崩溃前的最后口供能落盘 */
        private fun v8log(msg: String) = com.white.engine.core.FileLogger.w("V8Eval", msg)
    }

    private val global = JSObject(v8, this)

    /** 求值脚本 (filename 供异常定位)。无返回值的 __tick/脚本加载返回 null */
    fun evaluate(script: String): Any? = evaluate(script, "<eval>")

    fun evaluate(script: String, name: String): Any? {
        // T89: 编译/求值全链路打点 — name != "<eval>" 才是脚本加载 (每帧 tick 是 <eval>, 不打避免刷屏)
        // 这条 "executeScript 开始" 是 native 层崩溃前能留下的最后口供, 黑屏定位关键
        val trace = name != "<eval>"
        val t0 = if (trace) android.os.SystemClock.elapsedRealtime() else 0L
        if (trace) v8log("executeScript 开始: $name (${script.length / 1024}KB)")
        return try {
            val r = v8.executeScript(script, name, 0)
            if (trace) v8log("executeScript 完成: $name (${android.os.SystemClock.elapsedRealtime() - t0}ms)")
            if (r is V8Value) global.toKotlin(r) else r
        } catch (e: V8ResultUndefined) {
            // V8: 表达式无返回值时抛此异常 (对应 QuickJS 返回 undefined) — 吞掉, 返回 null
            if (trace) v8log("executeScript 完成(无返回): $name (${android.os.SystemClock.elapsedRealtime() - t0}ms)")
            null
        } catch (e: Throwable) {
            if (trace) com.white.engine.core.FileLogger.e("V8Eval", "executeScript 异常: $name ${e.javaClass.simpleName}: ${e.message}")
            throw e
        }
    }

    /** 全局对象 (bindObject 挂 __engine/__gl/__modNative 用) */
    fun getGlobalObject(): JSObject = global

    /** parseJSON("{}") → 空 V8Object (bindObject 的 holder) */
    fun parseJSON(json: String): JSObject = try {
        val o = v8.executeScript("JSON.parse('" + json.replace("'", "\\'") + "')") as? V8Object
            ?: V8Object(v8)
        JSObject(o, this)
    } catch (e: Throwable) { JSObject(V8Object(v8), this) }

    /**
     * 微任务泵 — V8 在每次脚本求值后自动排空 microtask 队列 (实测 Promise 链自动跑完),
     * 无需手动 pump (J2V8 的 pumpMessageLoop 是包私有, 老版手动调还 SIGSEGV)。
     * 保留方法签名只为与 QuickJS wrapper 对齐, 恒返回 0。
     */
    fun executePendingJob(): Int = 0

    /** 字节码 API — V8 用 JIT 动态编译, 无 QuickJS 字节码; 抛异常让 WhiteEngine 回退源码求值 */
    fun compile(src: String): ByteArray? = null
    fun execute(bytes: ByteArray): Any? = throw UnsupportedOperationException("V8: 无 QuickJS 字节码格式, 走源码求值")

    /** 释放 runtime (shutdown 用) */
    fun destroyContext() { try { v8.release() } catch (ignored: Throwable) {} }
}
