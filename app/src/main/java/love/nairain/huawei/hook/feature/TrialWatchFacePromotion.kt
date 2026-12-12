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
import java.util.concurrent.ConcurrentHashMap

/** Reuse the host completion entry and its original device callback on the verified host version. */
internal object TrialWatchFacePromotion {
    fun install(framework: XposedInterface, loader: ClassLoader, app: Context, resources: Resources, logger: ModuleLogger) {
        try {
            val base = "com.huawei.watchface."
            val trial = Class.forName(base + "l2", false, loader)
            val bean = Class.forName(base + "mvp.model.datatype.TryoutBean", false, loader)
            val start = trial.getDeclaredMethod("d", bean)
            val id = bean.getDeclaredMethod("getTryOutHiTopId")
            val version = bean.getDeclaredMethod("getVersion")
            val current = trial.getDeclaredField("d").apply {
                require(type == String::class.java)
                isAccessible = true
            }
            val complete = trial.getDeclaredMethod("e", String::class.java, String::class.java)
            val report = trial.getDeclaredMethod("b", Integer.TYPE, Any::class.java).apply { isAccessible = true }
            require(listOf(start, complete, report).all { it.returnType == Void.TYPE && !Modifier.isStatic(it.modifiers) })
            require(listOf(id, version).all { it.returnType == String::class.java })
            val main = Handler(Looper.getMainLooper())
            val pending = ConcurrentHashMap<String, TrialPromotionSession>()
            fun notice(message: String) {
                main.post { Toast.makeText(app, message, Toast.LENGTH_LONG).show() }
            }
            val hooks = TransactionalHooks(framework, logger)
            hooks.install("watchface.trial.promotion") {
                hooks.hook(report).setId("watchface.trial.promotion:reply")
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept { chain ->
                        // Always execute the original callback, including signature-cache and UI updates.
                        val original = chain.proceed()
                        val identity = chain.args[1] as? String
                        val session = identity?.let(pending::get)
                        if (identity != null && session != null) {
                            val code = chain.args[0] as Int
                            when (session.response(code, identity)) {
                                TrialPromotionSession.Result.SUCCESS -> {
                                    pending.remove(identity, session)
                                    logger.info("Host trial completion received matching device reply; retention unverified")
                                    notice(resources.getString(R.string.wf_trial_reply_received))
                                }
                                TrialPromotionSession.Result.FAILURE -> {
                                    pending.remove(identity, session)
                                    logger.warn("Host trial completion rejected: code=$code")
                                    notice(resources.getString(R.string.wf_trial_promotion_failed, code))
                                }
                                else -> Unit
                            }
                        }
                        original
                    }
                hooks.hook(start).setId("watchface.trial.promotion:installed")
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept { chain ->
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
                                        main.postDelayed({
                                            if (session.fail()) {
                                                pending.remove(taskId, session)
                                                logger.warn("Host trial completion reply timed out")
                                                notice(resources.getString(R.string.wf_trial_promotion_failed, -1))
                                            }
                                        }, 45_000)
                                        try {
                                            // The host clears waiting records, clears active state, stops its service,
                                            // notifies the page, and sends the device command with its own callback.
                                            complete.invoke(receiver, faceId, faceVersion)
                                            logger.info("Host trial completion entry invoked after trial installation")
                                        } catch (error: Exception) {
                                            if (session.fail()) {
                                                pending.remove(taskId, session)
                                                logger.warn("Host trial completion invocation failed: ${error.javaClass.simpleName}")
                                                notice(resources.getString(R.string.wf_trial_promotion_cleanup_failed))
                                            }
                                        }
                                    }
                                }
                            }
                        }.onFailure { logger.warn("Trial completion skipped: ${it.javaClass.simpleName}") }
                        original
                    }
                2
            }
        } catch (error: Throwable) {
            logger.warn("Trial completion unavailable: ${error.javaClass.simpleName}")
        }
    }
}
