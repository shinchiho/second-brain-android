package com.secondbrain.app.ui.share

import android.content.Intent
import android.net.Uri
import android.os.Build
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
 * 텍스트, URL, 이미지 공유를 모두 받아 로컬 대기열에 즉시 저장하고 토스트만 띄운 뒤 종료합니다.
 */
class ShareReceiverActivity : ComponentActivity() {
    private val urlRegex = Regex("""https?://\S+""")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val sharedText = intent?.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
        val sharedSubject = intent?.getStringExtra(Intent.EXTRA_SUBJECT)
        val firstUrl = urlRegex.find(sharedText)?.value

        val imageUris = mutableListOf<Uri>()
        if (intent?.action == Intent.ACTION_SEND) {
            val single = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(Intent.EXTRA_STREAM)
            }
            if (single != null) imageUris.add(single)
        } else if (intent?.action == Intent.ACTION_SEND_MULTIPLE) {
            val list = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
            }
            if (list != null) imageUris.addAll(list)
        }

        if (sharedText.isNotBlank() || !sharedSubject.isNullOrBlank() || imageUris.isNotEmpty()) {
            lifecycleScope.launch {
                val dao = AppDatabase.getInstance(applicationContext).pendingShareDao()
                val textBody = when {
                    sharedText.isNotBlank() -> sharedText
                    !sharedSubject.isNullOrBlank() -> sharedSubject
                    else -> "[이미지 공유 ${imageUris.size}장]"
                }
                dao.insert(
                    PendingShareEntity(
                        rawText = textBody,
                        sourceUrl = firstUrl,
                        sharedTitle = sharedSubject,
                        imageUri = imageUris.firstOrNull()?.toString()
                    )
                )
                ShareUploadWorker.enqueueWithDebounce(applicationContext)
                Toast.makeText(applicationContext, "세컨드브레인에 저장됨!", Toast.LENGTH_SHORT).show()
                finish()
            }
        } else {
            finish()
        }
    }
}
