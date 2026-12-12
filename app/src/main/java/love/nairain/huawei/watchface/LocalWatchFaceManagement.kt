package love.nairain.huawei.watchface

import android.content.res.Resources
import io.github.libxposed.api.XposedInterface
import love.nairain.huawei.R
import love.nairain.huawei.hook.TransactionalHooks
import love.nairain.huawei.hook.util.ModuleLogger
import java.lang.reflect.Modifier

/** Decorates device-reported local imports when the cloud catalogue has no matching product. */
internal object LocalWatchFaceManagement {
    fun install(framework: XposedInterface, loader: ClassLoader, resources: Resources,
        logger: ModuleLogger, ownsId: (String) -> Boolean) {
        try {
            val base = "com.huawei.hwdevice.mainprocess.mgr.hwmywatchfacemgr."
            val manager = Class.forName(base + "WatchFaceManager", false, loader)
            val response = Class.forName(base + "type.healthcloud.RecommendWatchFacesResponse", false, loader)
            val deviceFace = Class.forName(base + "type.weardevice.WatchFaceDto", false, loader)
            val installed = Class.forName(base + "type.h5pro.InstalledWatchFace", false, loader)
            val convert = manager.getDeclaredMethod("convertToInstalledWatchFace", response, deviceFace).apply {
                require(returnType == installed && !Modifier.isStatic(modifiers))
                isAccessible = true
            }
            val id = installed.getDeclaredMethod("getWatchFaceId")
            val status = installed.getDeclaredMethod("getStatus")
            val name = installed.getDeclaredMethod("getWatchFaceName")
            val icon = installed.getDeclaredMethod("getIconPicture")
            val preview = installed.getDeclaredMethod("getWatchFacePreview")
            val setName = installed.getDeclaredMethod("setWatchFaceName", String::class.java)
            val setIcon = installed.getDeclaredMethod("setIconPicture", String::class.java)
            val setStatus = installed.getDeclaredMethod("setStatus", Integer.TYPE)
            require(listOf(id, name, icon, preview).all { it.returnType == String::class.java })
            require(status.returnType == Integer.TYPE)
            require(listOf(setName, setIcon, setStatus).all { it.returnType == Void.TYPE })
            val hooks = TransactionalHooks(framework, logger)
            hooks.install("watchface.local.management") {
                hooks.hook(convert).setId("watchface.local.management:device-face")
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept { chain ->
                        val result = chain.proceed()
                        runCatching {
                            if (result != null) {
                                val faceId = id.invoke(result) as? String
                                if (faceId != null && ownsId(faceId) && status.invoke(result) == -1) {
                                    if ((name.invoke(result) as? String).isNullOrBlank()) {
                                        setName.invoke(result, resources.getString(R.string.wf_local_name, faceId))
                                    }
                                    val image = preview.invoke(result) as? String
                                    if ((icon.invoke(result) as? String).isNullOrBlank() &&
                                        image?.startsWith("data:image/") == true && image.length <= 4 * 1024 * 1024) {
                                        setIcon.invoke(result, image)
                                    }
                                    setStatus.invoke(result, 0)
                                    logger.info("Device-reported local import made available in watch face management")
                                }
                            }
                        }.onFailure { logger.warn("Local management metadata unavailable: ${it.javaClass.simpleName}") }
                        result
                    }
                1
            }
        } catch (error: Throwable) {
            logger.warn("Local management integration unavailable: ${error.javaClass.simpleName}")
        }
    }
}
