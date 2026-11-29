package com.secondbrain.app.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.secondbrain.app.R
import com.secondbrain.app.data.remote.MemoRepository
import com.secondbrain.app.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class SecondBrainWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            val summaryText = runCatching {
                val memos = MemoRepository().fetchMemos().take(4)
                if (memos.isEmpty()) {
                    "아직 저장된 메모가 없습니다.\n탭해서 첫 메모를 남겨보세요!"
                } else {
                    memos.joinToString("\n") { "• [${it.category}] ${it.title ?: it.rawText.take(22)}" }
                }
            }.getOrElse {
                "메모를 불러오려면 탭하세요."
            }

            val launchIntent = Intent(context, MainActivity::class.java)
            val pi = PendingIntent.getActivity(
                context,
                0,
                launchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            for (id in appWidgetIds) {
                val views = RemoteViews(context.packageName, R.layout.widget_second_brain).apply {
                    setTextViewText(R.id.widget_body, summaryText)
                    setOnClickPendingIntent(R.id.widget_root, pi)
                    setOnClickPendingIntent(R.id.widget_add_btn, pi)
                }
                appWidgetManager.updateAppWidget(id, views)
            }
            pendingResult.finish()
        }
    }
}
