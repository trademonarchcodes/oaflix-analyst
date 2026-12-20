package com.devlyon.oaflixanalyst

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.Window
import android.view.animation.LinearInterpolator
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.app.NotificationManagerCompat

/**
 * A platform-native, modal first-run setup. Only the existing interactive guide
 * can resolve its tutorial stage; no tutorial evidence is synthesized here.
 */
internal class FirstRunOnboarding(
    private val activity: Activity,
    account: String,
    private val role: String,
    restoredLegacySession: Boolean,
    private val changed: () -> Unit
) {
    private val prefs = activity.getSharedPreferences("oaflix_first_run_v1", Context.MODE_PRIVATE)
    private val key = "$role:$account"
    private val oldGuide = activity.getSharedPreferences("oaflix_walkthrough_v2", Context.MODE_PRIVATE)
    private val previousGuidance = oldGuide.contains("$key:completed") || oldGuide.contains("$key:skipped")
    private val progress = FirstRunProgress(
        stage = prefs.getInt("$key:stage", if (restoredLegacySession || previousGuidance) 6 else 1).coerceIn(1, 6),
        xOpened = prefs.getBoolean("$key:x", false),
        permissionsReviewed = prefs.getBoolean("$key:permissions", false),
        settingsReviewed = prefs.getBoolean("$key:settings", false),
        tutorialStarted = prefs.getBoolean("$key:tutorial", false),
        xUnavailable = prefs.getBoolean("$key:x_unavailable", false)
    )
    val stage get() = progress.stage
    val blocksApp get() = progress.blocksApp
    val tutorialRunning get() = stage == 4 && progress.tutorialStarted
    private var dialog: Dialog? = null
    private var notificationStatus: TextView? = null
    private var guideAvailable = true
    private var guideSkippable = true
    private val muted = Color.rgb(160, 160, 164)
    private val cardColor = Color.rgb(13, 13, 15)
    private val success = Color.rgb(96, 219, 142)

    init { save() }

    private fun save() {
        // Synchronously commit before handing control to another application.
        prefs.edit().putInt("$key:stage", stage).putBoolean("$key:x", progress.xOpened)
            .putBoolean("$key:permissions", progress.permissionsReviewed)
            .putBoolean("$key:settings", progress.settingsReviewed)
            .putBoolean("$key:tutorial", progress.tutorialStarted)
            .putBoolean("$key:x_unavailable", progress.xUnavailable).commit()
    }

    fun synchronize(hasGuide: Boolean, skippable: Boolean) {
        guideAvailable = hasGuide
        guideSkippable = skippable
        if (tutorialRunning && !hasGuide && progress.tutorialFinished()) {
            save()
            changed()
        }
        if (blocksApp) present() else dismiss()
    }

    fun dismiss() {
        notificationStatus = null
        dialog?.dismiss()
        dialog = null
    }

    private fun transition() {
        save()
        if (blocksApp) render() else dismiss()
        changed()
    }

    private fun dp(value: Int) = (activity.resources.displayMetrics.density * value + 0.5f).toInt()
    private fun rounded(color: Int, radius: Int, border: Int? = null) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
        if (border != null) setStroke(dp(1), border)
    }
    private fun text(value: String, size: Float, color: Int, bold: Boolean = false) = TextView(activity).apply {
        text = value
        textSize = size
        setTextColor(color)
        gravity = Gravity.CENTER
        if (bold) typeface = Typeface.create("sans-serif", Typeface.BOLD)
        setLineSpacing(dp(3).toFloat(), 1.05f)
    }
    private fun LinearLayout.add(item: View, top: Int = 0, width: Int = -1, height: Int = -2) {
        addView(item, LinearLayout.LayoutParams(width, height).apply { topMargin = dp(top); gravity = Gravity.CENTER_HORIZONTAL })
    }
    private fun pill(label: String, primary: Boolean = true, enabled: Boolean = true, action: () -> Unit) =
        Button(activity).apply {
            text = label
            isAllCaps = false
            textSize = 16f
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            setTextColor(if (primary) Color.BLACK else Color.WHITE)
            background = rounded(if (primary) Color.WHITE else Color.rgb(31, 31, 34), 32)
            backgroundTintList = null
            minHeight = dp(52)
            setPadding(dp(15), dp(10), dp(15), dp(10))
            isEnabled = enabled
            alpha = if (enabled) 1f else 0.36f
            setOnClickListener { action() }
        }

    private fun present() {
        if (activity.isFinishing || activity.isDestroyed || dialog?.isShowing == true) return
        dialog = object : Dialog(activity, android.R.style.Theme_Material_NoActionBar) {
            override fun onWindowFocusChanged(hasFocus: Boolean) {
                super.onWindowFocusChanged(hasFocus)
                if (hasFocus) refreshNotificationStatus()
            }
        }.apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setCancelable(false)
            setCanceledOnTouchOutside(false)
            show()
            window?.setLayout(-1, -1)
            window?.statusBarColor = Color.BLACK
            window?.navigationBarColor = Color.BLACK
        }
        render()
    }

    private fun refreshNotificationStatus() {
        notificationStatus?.text = if (NotificationManagerCompat.from(activity).areNotificationsEnabled())
            "✓ Notifications enabled" else "Notifications are off. You can enable them later."
    }

    private fun openX() {
        val oldValue = progress.xOpened
        progress.xOpened = true
        progress.xUnavailable = false
        save()
        try {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://x.com/watchOAFLIX")))
        } catch (_: Exception) {
            progress.xOpened = oldValue
            progress.xUnavailable = !oldValue
            save()
        }
        render()
    }

    private fun reviewNotifications() {
        progress.permissionsReviewed = true
        save()
        if (!NotificationManagerCompat.from(activity).areNotificationsEnabled()) {
            runCatching {
                if (Build.VERSION.SDK_INT >= 33 && activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                    activity.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 8130)
                } else if (Build.VERSION.SDK_INT >= 26) {
                    activity.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName))
                } else {
                    activity.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${activity.packageName}")))
                }
            }
        }
        render()
    }

    private fun reviewSettings() {
        try {
            activity.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${activity.packageName}")))
            progress.settingsReviewed = true
            save()
        } catch (_: Exception) { /* Keep the explicit keep-current-settings option available. */ }
        render()
    }

    private fun profile(): View {
        val box = FrameLayout(activity)
        val image = ImageView(activity).apply {
            setImageResource(R.drawable.oaflix_x_profile)
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = rounded(Color.BLACK, 80)
            clipToOutline = true
            contentDescription = "OAFLIX X account profile picture"
        }
        box.addView(image, FrameLayout.LayoutParams(dp(132), dp(132), Gravity.CENTER))
        box.addView(RingView(activity), FrameLayout.LayoutParams(dp(150), dp(150), Gravity.CENTER))
        return box
    }

    private fun render() {
        val current = dialog ?: return
        val scroll = ScrollView(activity).apply { isFillViewport = true; setBackgroundColor(Color.BLACK); fitsSystemWindows = true }
        val outer = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(22), dp(20), dp(22))
        }
        scroll.addView(outer, FrameLayout.LayoutParams(-1, -1))
        val body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = rounded(cardColor, 30, Color.rgb(28, 28, 30))
            setPadding(dp(24), dp(32), dp(24), dp(25))
        }
        val width = (activity.resources.displayMetrics.widthPixels - dp(40)).coerceAtMost(dp(480))
        outer.addView(body, LinearLayout.LayoutParams(width, -2))
        notificationStatus = null

        fun heading(title: String, description: String) {
            body.add(text(title, 27f, Color.WHITE, true), 20)
            body.add(text(description, 15f, muted), 14)
        }
        fun next(label: String = "Continue") {
            body.add(pill(label) { if (progress.advance()) transition() }, 15)
        }

        when (stage) {
            1 -> {
                body.add(profile(), width = dp(150), height = dp(150))
                heading("Welcome to OAFLIX", "Your next world of AI movies awaits. Join our community and stay connected.")
                body.add(pill(if (progress.xOpened) "✓  Opened X profile" else "X  Follow us on X") { openX() }, 24)
                body.add(text("Follow @watchOAFLIX", 13f, muted), 10)
                if (progress.xOpened) {
                    body.add(text("✓ Profile opened", 13f, success), 10)
                    next()
                } else if (progress.xUnavailable) {
                    body.add(text("X could not be opened on this device.", 13f, muted), 10)
                    next("Continue without opening")
                }
            }
            2 -> {
                body.add(text("◉", 44f, Color.WHITE, true))
                heading("Make it yours", "Choose which notifications OAFLIX may send. Files are accessed only when you select them; sound uses your device controls.")
                notificationStatus = text("", 14f, muted)
                body.add(notificationStatus!!, 20)
                refreshNotificationStatus()
                body.add(pill("Manage notifications") { reviewNotifications() }, 18)
                body.add(pill("Keep current permission", primary = false) {
                    progress.permissionsReviewed = true; transition()
                }, 10)
                if (progress.permissionsReviewed) {
                    body.add(text("✓ Permission choice recorded", 14f, success), 12)
                    next()
                }
            }
            3 -> {
                body.add(text("⚙", 44f, Color.WHITE))
                heading("Review your settings", when {
                    role == "viewer" -> "Review device app settings. Playback quality, subtitles, volume and downloads are available inside OAFLIX."
                    role.startsWith("studio") -> "Review device app settings. You can select and upload media with the system picker; broad storage access is not required."
                    else -> "Review device app settings. Your video is processed in a temporary workspace; select files with the system picker."
                })
                body.add(pill("Open app settings") { reviewSettings() }, 22)
                body.add(pill("Keep current settings", primary = false) {
                    progress.settingsReviewed = true; transition()
                }, 10)
                if (progress.settingsReviewed) {
                    body.add(text("✓ Settings reviewed", 14f, success), 12)
                    next()
                }
            }
            4 -> {
                body.add(text("◎", 48f, Color.WHITE, true))
                heading("Learn by doing", if (!guideAvailable) "Your role has no pending interactive walkthrough." else if (guideSkippable)
                    "Follow the highlighted features at your own pace. You can skip and replay the guide from Help."
                    else "Practice the highlighted actions with the built-in sample video. Complete each real action to continue.")
                body.add(pill(if (guideAvailable) "Start interactive walkthrough" else "Continue") {
                    if (progress.startTutorial()) {
                        if (!guideAvailable) progress.tutorialFinished()
                        transition()
                    }
                }, 24)
            }
            5 -> {
                body.add(text("✓", 52f, success, true))
                heading("You're ready!", "Your setup is saved. You can revisit feature guidance in the app whenever you need it.")
                next("Enter OAFLIX")
            }
        }
        val tracker = LinearLayout(activity).apply { gravity = Gravity.CENTER; orientation = LinearLayout.HORIZONTAL }
        for (index in 1..5) tracker.addView(View(activity).apply {
            background = rounded(if (index < stage) success else if (index == stage) Color.WHITE else Color.rgb(56, 56, 60), 8)
        }, LinearLayout.LayoutParams(dp(if (index == stage) 25 else 8), dp(7)).apply { marginStart = dp(4); marginEnd = dp(4) })
        body.add(tracker, 29)
        body.add(text("STEP $stage OF 5", 12f, muted, true), 10)
        current.setContentView(scroll)
        current.window?.setLayout(-1, -1)
    }

    private class RingView(context: Context) : View(context) {
        private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = resources.displayMetrics.density * 2.5f
            strokeCap = Paint.Cap.ROUND
        }
        private var animator: ObjectAnimator? = null
        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            if (Build.VERSION.SDK_INT >= 26 && !ValueAnimator.areAnimatorsEnabled()) return
            animator = ObjectAnimator.ofFloat(this, "rotation", 0f, 360f).apply {
                duration = 1800; repeatCount = ValueAnimator.INFINITE; interpolator = LinearInterpolator(); start()
            }
        }
        override fun onDetachedFromWindow() { animator?.cancel(); animator = null; super.onDetachedFromWindow() }
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val inset = pen.strokeWidth * 1.5f
            pen.color = Color.rgb(47, 47, 50)
            canvas.drawOval(inset, inset, width - inset, height - inset, pen)
            pen.color = Color.WHITE
            canvas.drawArc(inset, inset, width - inset, height - inset, -90f, 100f, false, pen)
        }
    }

    companion object {
        fun isExistingRestoredInstall(activity: Activity, restored: Boolean): Boolean {
            if (!restored) return false
            return runCatching {
                val info = activity.packageManager.getPackageInfo(activity.packageName, 0)
                info.firstInstallTime < info.lastUpdateTime
            }.getOrDefault(false)
        }
    }
}
