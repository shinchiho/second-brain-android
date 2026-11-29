package com.secondbrain.app.notify

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import com.secondbrain.app.R
import com.secondbrain.app.data.remote.MemoDto
import com.secondbrain.app.ui.MainActivity

object LockScreenNotifier {
    private const val CHANNEL_ID = "second_brain_lock_pin"
    private const val NOTIF_ID = 202611

    fun showPinnedSummary(context: Context, memos: List<MemoDto>, enabled: Boolean) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (!enabled) {
            nm.cancel(NOTIF_ID)
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "잠금화면 메모 고정",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                lockscreenVisibility = NotificationCompat.VISIBILITY_PUBLIC
            }
            nm.createNotificationChannel(ch)
        }

        val intent = Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val pi = PendingIntent.getActivity(
            context,
            202,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val top = memos.take(4)
        val body = if (top.isEmpty()) {
            "탭해서 바로 메모를 남기세요"
        } else {
            top.joinToString("\n") { "• [${it.category}] ${it.title ?: it.rawText.take(22)}" }
        }

        val notif = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_edit)
            .setContentTitle("세컨드브레인 (${memos.size}건)")
            .setContentText(top.firstOrNull()?.title ?: "탭해서 메모 열기")
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setContentIntent(pi)
            .build()

        nm.notify(NOTIF_ID, notif)
    }
}
