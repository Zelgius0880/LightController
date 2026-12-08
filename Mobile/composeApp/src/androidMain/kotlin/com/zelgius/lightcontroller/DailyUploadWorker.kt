package com.zelgius.lightcontroller

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.google.firebase.crashlytics.FirebaseCrashlytics
import com.zelgius.lightcontroller.data.ServerService
import com.zelgius.lightcontroller.domain.repository.StoredImageRepository
import com.zelgius.lightcontroller.domain.repository.settings.SettingsRepositoryImpl
import com.zelgius.lightcontroller.domain.repository.web.ServerRepository
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atTime
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.Json
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.toJavaDuration

class DailyUploadWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    private val serverRepository = ServerRepository(
        serverService = ServerService(platformHttpClient {
            install(ContentNegotiation) {
                json(Json {
                    ignoreUnknownKeys = true
                    prettyPrint = true
                })
            }

            install(HttpTimeout) {
                requestTimeoutMillis = 10 * 60 * 1000 // 10 minutes
                connectTimeoutMillis = 30_000        // 30 seconds
                socketTimeoutMillis = 60_000         // 1 minute of inactivity allowed
            }
        }),
        settingsRepository = SettingsRepositoryImpl(Factory(appContext).createDataStore())
    )

    private val storedImageRepository = StoredImageRepository(appContext)

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            val success = performUpload()

            if (success) {
                scheduleNext(applicationContext)
                Result.success()
            } else {
                if(runAttemptCount < 3) {
                    Result.retry()
                }else {
                    scheduleNext(applicationContext)
                    Result.failure()
                }
            }
        } catch (e: Exception) {
            FirebaseCrashlytics.getInstance().recordException(e)
            Result.retry()
        }
    }

    private suspend fun performUpload(): Boolean {
        val image = storedImageRepository.getThumbnails().random().let {
            storedImageRepository.restoreFullImage(it.id)
        }?: run {
            FirebaseCrashlytics.getInstance().recordException(Exception("Not thumbnails found"))
            return false
        }

        serverRepository.uploadImage(image.pixels)

        return true
    }

    companion object {
        const val TAG = "DailyUploadWorker"

        fun scheduleNext(context: Context) {
            val now = Clock.System.now()
            var next =
                now.toLocalDateTime(TimeZone.currentSystemDefault()).date.atTime(hour = 6, minute = 0, second = 0).toInstant(
                    TimeZone.currentSystemDefault()
                )
            if (next < now) next += 1.days

            val request = OneTimeWorkRequestBuilder<DailyUploadWorker>()
                .setInitialDelay((next - now).toJavaDuration())
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                )
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10.minutes.toJavaDuration())
                .build()

            WorkManager.getInstance(context)
                .enqueueUniqueWork(TAG, ExistingWorkPolicy.REPLACE, request)
        }
    }
}