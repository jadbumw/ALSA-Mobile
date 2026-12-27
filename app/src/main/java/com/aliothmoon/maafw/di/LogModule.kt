package com.aliothmoon.maafw.di

import com.aliothmoon.maafw.constant.AppPaths
import com.aliothmoon.maafw.log.AlasLogMirror
import com.aliothmoon.maafw.log.HangarHarvestTracker
import com.aliothmoon.maafw.log.AlasLogSource
import com.aliothmoon.maafw.log.LogCleaner
import com.aliothmoon.maafw.log.LogExportService
import com.aliothmoon.maafw.log.MounterLoadSampler
import com.aliothmoon.maafw.log.MounterLog
import com.aliothmoon.maafw.log.MounterLogFormat
import org.koin.android.ext.koin.androidContext
import org.koin.dsl.module
import java.io.File

val logModule = module {
    single { AlasLogSource(androidContext()) }
    single { HangarHarvestTracker(androidContext()) }
    single {
        AlasLogMirror(
            alasLogDir = get<AlasLogSource>().logDir(),
            emitAlas = { source, timestamp, level, message ->
                MounterLog.alas(source, timestamp, level, message)
            },
            emitEvent = { level, source, message, timestamp ->
                MounterLog.event(level, source, message, timestamp)
            },
            onAlasMessage = { message ->
                get<HangarHarvestTracker>().onAlasMessage(message)
            },
        )
    }
    single {
        MounterLoadSampler(
            context = androidContext(),
            contextState = { get<AlasLogMirror>().context() },
        )
    }
    single {
        LogCleaner(
            alasLogSource = get(),
            mounterDir = File(AppPaths.LOG_DIR, MounterLogFormat.DIR_NAME),
            rootLogDir = AppPaths.LOG_DIR,
            diagnosticsDir = AppPaths.DEBUG_DIR,
        )
    }
    single {
        LogExportService(
            context = androidContext(),
            mounterDir = { File(AppPaths.LOG_DIR, MounterLogFormat.DIR_NAME) },
            diagnosticsDir = { AppPaths.DEBUG_DIR },
            alasLogDir = { get<AlasLogSource>().logDir() },
        )
    }
}