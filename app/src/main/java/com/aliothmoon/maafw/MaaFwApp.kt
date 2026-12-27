package com.aliothmoon.maafw

import android.app.Application
import com.aliothmoon.maafw.constant.AppPaths
import com.aliothmoon.maafw.di.AppCoroutineScope
import com.aliothmoon.maafw.di.coreModule
import com.aliothmoon.maafw.di.hostModule
import com.aliothmoon.maafw.di.logModule
import com.aliothmoon.maafw.di.privilegedModule
import com.aliothmoon.maafw.di.prootModule
import com.aliothmoon.maafw.di.provisionModule
import com.aliothmoon.maafw.di.viewModelModule
import com.aliothmoon.maafw.log.AlasLogMirror
import com.aliothmoon.maafw.log.CrashHandler
import com.aliothmoon.maafw.log.LogCleaner
import com.aliothmoon.maafw.log.LogTreeHolder
import com.aliothmoon.maafw.log.MounterLoadSampler
import com.aliothmoon.maafw.log.MounterLog
import com.aliothmoon.maafw.privileged.PermissionManager
import com.aliothmoon.maafw.privileged.RemoteServiceManager
import com.aliothmoon.maafw.proot.AlasRunController
import com.aliothmoon.maafw.service.AppForegroundTracker
import com.aliothmoon.maafw.service.HostState
import com.aliothmoon.maafw.settings.AppSettingsManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.android.ext.android.inject
import org.koin.android.ext.koin.androidContext
import org.koin.android.ext.koin.androidLogger
import org.koin.core.Koin
import org.koin.core.context.startKoin
import org.koin.core.logger.Level
import org.koin.core.qualifier.named
import timber.log.Timber

class MaaFwApp : Application() {

    private val settings by inject<AppSettingsManager>()

    override fun onCreate() {
        super.onCreate()
        AppPaths.init(this)
        // 挂载器日志要在 CrashHandler / proot / Timber 之前就绪
        MounterLog.init(AppPaths.LOG_DIR)
        MounterLog.sessionHeader(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE, BuildConfig.BUILD_TYPE)
        CrashHandler().install()
        val app = this
        val koin = startKoin {
            androidLogger(if (BuildConfig.DEBUG) Level.DEBUG else Level.NONE)
            androidContext(app)
            modules(
                coreModule,
                privilegedModule,
                hostModule,
                logModule,
                provisionModule,
                prootModule,
                viewModelModule,
            )
        }.koin
        LogTreeHolder().setup()
        val appScope = koin.get<CoroutineScope>(named<AppCoroutineScope>())
        val alasLogMirror = koin.get<AlasLogMirror>()
        val loadSampler = koin.get<MounterLoadSampler>()
        appScope.launch {
            // 单向镜像 ALAS 日志进挂载器，并周期性写入 task/action/scene/load 上下文
            launch(MaaDispatchers.IO) { alasLogMirror.run() }
            launch(MaaDispatchers.IO) { loadSampler.run() }
            // 日志只保留近 3 天：不提供关闭开关，冷启动立即清理，运行期每 6 小时复查一次
            launch(MaaDispatchers.IO) {
                while (isActive) {
                    runCatching { koin.get<LogCleaner>().cleanOutdated() }
                        .onFailure { Timber.w(it, "LogCleaner 执行失败") }
                    delay(LOG_CLEANUP_INTERVAL_MS)
                }
            }
            settings.loaded.first { it }
            withContext(Dispatchers.Main) { postCreate(koin) }
        }
    }

    fun postCreate(koin: Koin) {
        AppForegroundTracker.attach()
        koin.get<PermissionManager>()
        val provider = koin.get<AppSettingsManager>().startupBackend::value
        RemoteServiceManager.initialize(this, provider)
        koin.get<HostState>().start()
        koin.get<AlasRunController>().start()
    }

    private companion object {
        const val LOG_CLEANUP_INTERVAL_MS = 6L * 60 * 60 * 1000
    }
}