package com.secondbrain.app.worker

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.secondbrain.app.data.local.AppDatabase
import com.secondbrain.app.data.remote.IngestRequest
import com.secondbrain.app.data.remote.MemoRepository
import com.secondbrain.app.widget.SecondBrainWidgetProvider
import java.io.File
import java.util.concurrent.TimeUnit

class ShareUploadWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val dao = AppDatabase.getInstance(applicationContext).pendingShareDao()
        val pending = dao.getPending()
        if (pending.isEmpty()) return Result.success()

        val repo = MemoRepository()
        val twoMinutesMillis = 120_000L

        // Merge consecutive shares sent within 2 minutes into one memo
        val batches = mutableListOf<List<com.secondbrain.app.data.local.PendingShareEntity>>()
        var current = mutableListOf(pending.first())
        for (i in 1 until pending.size) {
            val prev = current.last()
            val curr = pending[i]
            if (curr.createdAtMillis - prev.createdAtMillis <= twoMinutesMillis) {
                current.add(curr)
            } else {
                batches.add(current)
                current = mutableListOf(curr)
            }
        }
        batches.add(current)

        return try {
            for (group in batches) {
                val combinedText = group.map { it.rawText }.filter { it.isNotBlank() }.joinToString("\n")
                val firstUrl = group.firstNotNullOfOrNull { it.sourceUrl }
                val firstTitle = group.firstNotNullOfOrNull { it.sharedTitle }
                val localPath = group.firstNotNullOfOrNull { it.imageUri }
                var uploadedImgUrl: String? = null
                if (!localPath.isNullOrBlank()) {
                    val f = File(localPath)
                    if (f.exists()) {
                        uploadedImgUrl = runCatching { repo.uploadImage(f.readBytes()) }.getOrNull()
                    }
                }
                repo.ingestMemo(
                    IngestRequest(
                        rawText = combinedText,
                        sourceUrl = firstUrl,
                        sharedTitle = firstTitle,
                        imageUrl = uploadedImgUrl
                    )
                )
                dao.markUploaded(group.map { it.id })
                if (!localPath.isNullOrBlank()) {
                    runCatching { File(localPath).delete() }
                }
            }
            SecondBrainWidgetProvider.refreshAllWidgets(applicationContext)
            Result.success()
        } catch (e: Exception) {
            Result.retry()
        }
    }

    companion object {
        fun enqueueWithDebounce(context: Context) {
            val request = OneTimeWorkRequestBuilder<ShareUploadWorker>()
                .setInitialDelay(4, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                "share_upload_debounce",
                ExistingWorkPolicy.REPLACE,
                request
            )
        }
    }
}
