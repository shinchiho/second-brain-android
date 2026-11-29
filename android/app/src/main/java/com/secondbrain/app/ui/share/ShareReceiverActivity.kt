package com.secondbrain.app.ui.share

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.secondbrain.app.data.local.AppDatabase
import com.secondbrain.app.data.local.PendingShareEntity
import com.secondbrain.app.worker.ShareUploadWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * 1초 무전환 공유 수신 오버레이:
 * 텍스트, URL, 이미지(내부 JPEG 리사이즈 복사)를 받아 로컬 대기열에 저장하고 즉시 종료합니다.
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
                val localImagePath = withContext(Dispatchers.IO) {
                    imageUris.firstOrNull()?.let { copyAndCompressImage(it) }
                }
                val dao = AppDatabase.getInstance(applicationContext).pendingShareDao()
                val textBody = when {
                    sharedText.isNotBlank() -> sharedText
                    !sharedSubject.isNullOrBlank() -> sharedSubject
                    else -> "사진 메모"
                }
                dao.insert(
                    PendingShareEntity(
                        rawText = textBody,
                        sourceUrl = firstUrl,
                        sharedTitle = sharedSubject,
                        imageUri = localImagePath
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

    private fun copyAndCompressImage(uri: Uri): String? {
        return runCatching {
            val input = contentResolver.openInputStream(uri) ?: return null
            val original = input.use { BitmapFactory.decodeStream(it) } ?: return null
            val maxDim = 1080
            val scale = minOf(1f, maxDim.toFloat() / maxOf(original.width, original.height))
            val targetW = (original.width * scale).toInt().coerceAtLeast(1)
            val targetH = (original.height * scale).toInt().coerceAtLeast(1)
            val resized = if (scale < 1f) Bitmap.createScaledBitmap(original, targetW, targetH, true) else original

            val dir = File(filesDir, "shared_images").apply { mkdirs() }
            val outFile = File(dir, "img_${System.currentTimeMillis()}.jpg")
            val bos = ByteArrayOutputStream()
            resized.compress(Bitmap.CompressFormat.JPEG, 82, bos)
            outFile.writeBytes(bos.toByteArray())
            if (resized != original) resized.recycle()
            original.recycle()
            outFile.absolutePath
        }.getOrNull()
    }
}
