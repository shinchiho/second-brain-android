package com.secondbrain.app.ui.share

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.secondbrain.app.data.local.AppDatabase
import com.secondbrain.app.data.local.PendingShareEntity
import com.secondbrain.app.worker.ShareUploadWorker
import kotlinx.coroutines.launch

/**
 * 1초 무전환 공유 수신 오버레이:
 * 투명 테마로 즉시 저장 큐에 넣고 토스트만 띄운 뒤 바로 종료되어 보던 앱 흐름을 끊지 않습니다.
 */
class ShareReceiverActivity : ComponentActivity() {
    private val urlRegex = Regex("""https?://\S+""")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val sharedText = intent?.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
        val sharedSubject = intent?.getStringExtra(Intent.EXTRA_SUBJECT)
        val firstUrl = urlRegex.find(sharedText)?.value

        if (sharedText.isNotBlank() || !sharedSubject.isNullOrBlank()) {
            lifecycleScope.launch {
                val dao = AppDatabase.getInstance(applicationContext).pendingShareDao()
                dao.insert(
                    PendingShareEntity(
                        rawText = sharedText.ifBlank { sharedSubject.orEmpty() },
                        sourceUrl = firstUrl,
                        sharedTitle = sharedSubject,
                        imageUri = null
                    )
                )
                ShareUploadWorker.enqueueWithDebounce(applicationContext)
                Toast.makeText(applicationContext, "세컨드브레인에 저장 중! 계속 보세요", Toast.LENGTH_SHORT).show()
                finish()
            }
        } else {
            finish()
        }
    }
}
