package com.craft.capturespace.ai

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.craft.capturespace.App
import com.craft.capturespace.data.Status
import java.util.concurrent.TimeUnit

/**
 * Background retry of an AI analysis that failed for a temporary reason: HTTP 429/503,
 * a timeout or a network error. WorkManager waits for a connection and retries with
 * exponential backoff (30 s, 60 s, 120 s…), even if the app is closed.
 */
internal object AnalysisRetry {
    private const val TAG = "ai-analysis-retry"
    private fun workName(id: Long) = "ai-analysis-retry-$id"

    fun schedule(ctx: Context, id: Long) {
        val request = OneTimeWorkRequestBuilder<AnalysisRetryWorker>()
            .setInputData(workDataOf(AnalysisRetryWorker.KEY_CARD_ID to id))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .addTag(TAG)
            .build()
        try {
            WorkManager.getInstance(ctx.applicationContext)
                .enqueueUniqueWork(workName(id), ExistingWorkPolicy.REPLACE, request)
        } catch (_: Exception) {
            // If WorkManager isn't available the card stays in its amber retrying state.
        }
    }

    fun cancel(ctx: Context, id: Long) {
        try {
            WorkManager.getInstance(ctx.applicationContext).cancelUniqueWork(workName(id))
        } catch (_: Exception) {
        }
    }
}

/** Runs one analysis attempt; [Result.retry] lets WorkManager apply exponential backoff. */
class AnalysisRetryWorker(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {
    override fun doWork(): Result {
        val id = inputData.getLong(KEY_CARD_ID, -1L)
        if (id <= 0) return Result.success()
        val app = App.instance
        val card = app.repo.card(id)
        if (card == null || card.deletedAt != null) return Result.success()
        return try {
            Pipeline.processFromWorker(applicationContext, id)
            val after = app.repo.card(id)
            if (after != null && after.deletedAt == null && after.status == Status.RETRYING) Result.retry()
            else Result.success()
        } catch (_: Exception) {
            Result.retry()
        }
    }

    companion object {
        const val KEY_CARD_ID = "card_id"
    }
}
