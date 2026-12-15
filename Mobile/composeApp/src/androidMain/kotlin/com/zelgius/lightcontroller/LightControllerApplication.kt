package com.zelgius.lightcontroller

import android.app.Application
import android.content.Context
import com.zelgius.dailyworker.DailyRunWorker

class LightControllerApplication : Application() {

    override fun onCreate() {
        super.onCreate()

        scheduleDailyUpload(this)
    }
    fun scheduleDailyUpload(context: Context) {
        DailyRunWorker.schedule(
            context = context,
            workerClass = DailyUploadWorker::class,
            time = DailyUploadWorker.WORKER_START_TIME
        )
    }
}