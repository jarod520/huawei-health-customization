package love.nairain.huawei.hook.feature

import android.content.Context
import android.content.res.Resources
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import io.github.libxposed.api.XposedInterface
import love.nairain.huawei.R
import love.nairain.huawei.hook.TransactionalHooks
import love.nairain.huawei.hook.util.ModuleLogger
import love.nairain.huawei.watchface.TrialPromotionSession
import java.lang.reflect.Modifier
import java.lang.reflect.Proxy
import java.util.concurrent.ConcurrentHashMap

/** 17.0.11.300：试用安装成功后的服务入口触发设备转正，保留试用直到设备确认。 */
internal object TrialWatchFacePromotion {
    fun install(framework: XposedInterface, loader: ClassLoader, app: Context, resources: Resources, logger: ModuleLogger) {
        try {
            val base = "com.huawei.watchface."
            val trial = Class.forName(base + "l2", false, loader)
            val bean = Class.forName(base + "mvp.model.datatype.TryoutBean", false, loader)
            val manager = Class.forName(base + "api.HwWatchFaceManager", false, loader)
            val callback = Class.forName(base + "utils.callback.IBaseResponseCallback", false, loader)
            val start = trial.getDeclaredMethod("d", bean)
            val id = bean.getDeclaredMethod("getTryOutHiTopId")
            val version = bean.getDeclaredMethod("getVersion")
            val current = trial.getDeclaredField("d").apply { require(type == String::class.java); isAccessible = true }
            val clear = trial.getDeclaredMethod("b")
            val stop = trial.getDeclaredMethod("a")
            val notifyOver = trial.getDeclaredMethod("a", String::class.java, String::class.java, String::class.java)
            val report = trial.getDeclaredMethod("b", Integer.TYPE, Any::class.java)
            val getManager = manager.getDeclaredMethod("getInstance", Context::class.java)
            val promote = manager.getDeclaredMethod("notifyTryOutWatchFacePaid", String::class.java, String::class.java, callback)
            require(callback.isInterface)
            require(listOf(start, clear, stop, notifyOver, report, promote).all { it.returnType == Void.TYPE && !Modifier.isStatic(it.modifiers) })
            require(listOf(id, version).all { it.returnType == String::class.java })
            val main = Handler(Looper.getMainLooper())
            val pending = ConcurrentHashMap<String, TrialPromotionSession>()
            fun notice(message: String) {
                main.post {
                    Toast.makeText(app, message, Toast.LENGTH_LONG).show()
                }
            }
            val hooks = TransactionalHooks(framework, logger)
            hooks.install("watchface.trial.promotion") {
                hooks.hook(start).setId("watchface.trial.promotion:installed")
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept { chain ->
                        // 先启动官方试用计时；转正失败时仍保留完整的官方试用行为。
                        val original = chain.proceed()
                        runCatching {
                            val receiver = chain.thisObject
                            val value = chain.args[0]
                            val faceId = id.invoke(value) as? String
                            val faceVersion = version.invoke(value) as? String
                            if (!faceId.isNullOrBlank() && !faceVersion.isNullOrBlank()) {
                                val taskId = "${faceId}_${faceVersion}"
                                if (current.get(receiver) == taskId) {
                                    val session = TrialPromotionSession(taskId)
                                    if (pending.putIfAbsent(taskId, session) == null) {
                                        fun failed(code: Int) {
                                            if (session.fail()) {
                                                pending.remove(taskId, session)
                                                logger.warn("Watch face trial promotion failed: code=$code")
                                                notice(resources.getString(R.string.wf_trial_promotion_failed, code))
                                            }
                                        }
                                        val listener = Proxy.newProxyInstance(loader, arrayOf(callback)) { proxy, method, args ->
                                            when (method.name) {
                                                "hashCode" -> System.identityHashCode(proxy)
                                                "equals" -> proxy === args?.getOrNull(0)
                                                "toString" -> "WatchFaceTrialPromotionCallback"
                                                "onError" -> { failed(args?.getOrNull(0) as? Int ?: -1); null }
                                                "onResponse" -> {
                                                    val code = args?.getOrNull(0) as? Int ?: -1
                                                    when (session.response(code, args?.getOrNull(1))) {
                                                        TrialPromotionSession.Result.SUCCESS -> {
                                                            pending.remove(taskId, session)
                                                            main.post {
                                                                var stage = "check active trial"
                                                                runCatching {
                                                                    if (current.get(receiver) != taskId) {
                                                                        logger.warn("Trial promotion reply matched, but the active trial had changed")
                                                                        notice(resources.getString(R.string.wf_trial_promotion_stale))
                                                                        return@post
                                                                    }
                                                                    stage = "clear trial state"
                                                                    clear.invoke(receiver)
                                                                    stage = "stop trial timer"
                                                                    stop.invoke(receiver)
                                                                    stage = "notify trial completion"
                                                                    notifyOver.invoke(receiver, "1", faceId, "1")
                                                                    stage = "report device reply"
                                                                    report.invoke(receiver, code, args?.getOrNull(1))
                                                                    logger.info("Trial promotion reply matched and local trial cleanup completed; retention unverified")
                                                                    notice(resources.getString(R.string.wf_trial_reply_received))
                                                                }.onFailure {
                                                                    logger.warn("Trial promotion failed during $stage: ${it.javaClass.simpleName}")
                                                                    notice(resources.getString(R.string.wf_trial_promotion_cleanup_failed))
                                                                }
                                                            }
                                                        }
                                                        TrialPromotionSession.Result.FAILURE -> {
                                                            pending.remove(taskId, session)
                                                            logger.warn("Watch face trial promotion rejected: code=$code")
                                                            notice(resources.getString(R.string.wf_trial_promotion_failed, code))
                                                        }
                                                        else -> Unit
                                                    }
                                                    null
                                                }
                                                else -> null
                                            }
                                        }
                                        main.postDelayed({ failed(-1) }, 45_000)
                                        try {
                                            promote.invoke(getManager.invoke(null, app), faceId, faceVersion, listener)
                                            logger.info("Watch face trial promotion requested after successful trial installation")
                                        } catch (error: Exception) { failed(-2) }
                                    }
                                }
                            }
                        }.onFailure { logger.warn("Trial promotion skipped: ${it.javaClass.simpleName}") }
                        original
                    }
                1
            }
        } catch (error: Throwable) {
            logger.warn("Trial promotion unavailable: ${error.javaClass.simpleName}")
        }
    }
}
