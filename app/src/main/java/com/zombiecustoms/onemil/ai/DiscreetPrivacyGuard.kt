package com.zombiecustoms.onemil.ai

import android.app.Activity
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PersistableBundle
import android.view.WindowManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

object DiscreetPrivacyGuard {
    private const val STANDARD_ALIAS = "com.zombiecustoms.onemil.ai.LauncherStandard"
    private const val MINIMAL_ALIAS = "com.zombiecustoms.onemil.ai.LauncherMinimal"
    private var clearJob: Job? = null

    fun setScreenCaptureProtection(activity: Activity, enabled: Boolean) {
        if (enabled) {
            activity.window.setFlags(
                WindowManager.LayoutParams.FLAG_SECURE,
                WindowManager.LayoutParams.FLAG_SECURE
            )
        } else {
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    fun isMinimalistLauncherEnabled(context: Context): Boolean {
        val state = context.packageManager.getComponentEnabledSetting(
            ComponentName(context, MINIMAL_ALIAS)
        )
        return state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
    }

    fun setMinimalistLauncher(context: Context, minimal: Boolean) {
        val pm = context.packageManager
        val enableTarget = if (minimal) MINIMAL_ALIAS else STANDARD_ALIAS
        val disableTarget = if (minimal) STANDARD_ALIAS else MINIMAL_ALIAS

        pm.setComponentEnabledSetting(
            ComponentName(context, enableTarget),
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
            PackageManager.DONT_KILL_APP
        )
        pm.setComponentEnabledSetting(
            ComponentName(context, disableTarget),
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP
        )
    }

    fun copyDiscreetlyWithAutoWipe(
        context: Context,
        scope: CoroutineScope,
        label: String,
        secretText: String,
        ttlSeconds: Int = 30
    ) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        val clip = ClipData.newPlainText(label, secretText)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            clip.description.extras = PersistableBundle().apply {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
        } else {
            clip.description.extras = PersistableBundle().apply {
                putBoolean("android.content.extra.IS_SENSITIVE", true)
            }
        }
        cm.setPrimaryClip(clip)

        clearJob?.cancel()
        if (ttlSeconds > 0) {
            clearJob = scope.launch {
                delay(ttlSeconds * 1000L)
                scrubClipboardNow(context)
            }
        }
    }

    fun scrubClipboardNow(context: Context) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            cm.clearPrimaryClip()
        } else {
            cm.setPrimaryClip(ClipData.newPlainText("", ""))
        }
    }
}
