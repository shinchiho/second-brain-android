package com.secondbrain.app

import android.app.Application
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.secondbrain.app.ui.share.ShareReceiverActivity

class SecondBrainApp : Application() {
    override fun onCreate() {
        super.onCreate()
        registerDirectShareShortcut()
    }

    private fun registerDirectShareShortcut() {
        val shortcut = ShortcutInfoCompat.Builder(this, "quick_save_second_brain")
            .setShortLabel("세컨드브레인 저장")
            .setLongLabel("세컨드브레인에 1초 저장")
            .setIcon(IconCompat.createWithResource(this, android.R.drawable.ic_menu_save))
            .setIntent(Intent(this, ShareReceiverActivity::class.java).apply {
                action = Intent.ACTION_SEND
            })
            .setCategories(setOf("com.secondbrain.app.category.QUICK_SAVE"))
            .setLongLived(true)
            .build()

        ShortcutManagerCompat.pushDynamicShortcut(this, shortcut)
    }
}
