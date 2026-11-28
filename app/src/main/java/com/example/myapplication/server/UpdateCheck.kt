package com.example.myapplication.server

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.myapplication.BuildConfig
import java.util.concurrent.TimeUnit

/**
 * Раз в сутки проверяем новую сборку и показываем уведомление — даже если приложение не открывали.
 * Только для direct: версию из RuStore обновляет сам RuStore (SDK проверяет при открытии).
 */
class UpdateCheckWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val ctx = applicationContext
        val release = runCatching { AppUpdate(ctx).check(force = true) }.getOrNull()
            ?: return Result.success()
        if (!AppUpdate.shouldNotify(ctx, release)) return Result.success()
        AppUpdate.markNotified(ctx, release)
        showUpdateNotification(ctx, release)
        return Result.success()
    }
}

object UpdateCheck {
    private const val WORK = "app_update_check"

    /** Ставим один раз; WorkManager сам повторит через сутки, даже после перезагрузки. */
    fun schedule(ctx: Context) {
        if (!BuildConfig.SELF_UPDATE) return
        val request = PeriodicWorkRequestBuilder<UpdateCheckWorker>(1, TimeUnit.DAYS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInitialDelay(30, TimeUnit.MINUTES)
            .build()
        runCatching {
            WorkManager.getInstance(ctx)
                .enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}
