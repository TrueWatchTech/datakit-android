package com.ft.replay

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.webkit.WebView
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.OneShotPreDrawListener
import com.ft.R
import com.ft.sdk.FTAutoTrack
import com.ft.webview.TCWebView
import kotlin.math.roundToInt

/** Each scene has its own Activity lifecycle so that Replay can capture a fresh RUM View. */
class ReplayGalleryActivity : AppCompatActivity() {
    companion object {
        private const val EXTRA_COMPOSE = "compose"

        @JvmStatic
        fun composeIntent(context: Context): Intent =
            Intent(context, ReplayGalleryActivity::class.java).putExtra(EXTRA_COMPOSE, true)
    }

    private val scenes = linkedMapOf(
        "native-images" to "Native images and scaling",
        "native-bitmap" to "Software and hardware bitmaps",
        "native-text" to "Native text and drawables",
        "native-controls" to "Native controls and progress",
        "native-material" to "Material components",
        "native-list" to "List scrolling and recycling",
        "native-privacy" to "Privacy overrides",
        "native-picker" to "Pickers and dropdowns",
        "compose-images" to "Compose images and tints",
        "compose-async" to "Async images in Compose",
        "compose-text" to "Compose text and input",
        "compose-controls" to "Compose controls and progress",
        "compose-layout" to "Compose scrolling and interop",
        "compose-origin" to "Full-screen image in Compose",
        "windows" to "Overlays and windows",
        "webview" to "WebView container",
        "webview-x5" to "X5 WebView container",
        "native-custom" to "Action bar and custom images"
    )
    private val ink = Color.rgb(22, 43, 72)
    private val blue = Color.rgb(36, 91, 215)
    private val paper = Color.rgb(243, 246, 250)
    private var webView: WebView? = null
    private var x5: TCWebView? = null
    private var popup: PopupWindow? = null
    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        val scene = intent.getStringExtra("scene")?.takeIf { it in scenes }
        if (scene == "native-custom") {
            setTheme(com.google.android.material.R.style.Theme_MaterialComponents_Light_DarkActionBar)
        }
        super.onCreate(savedInstanceState)
        window.statusBarColor = ink
        val compose = scene?.let(::isComposeScene) ?: intent.getBooleanExtra(EXTRA_COMPOSE, false)
        title = scenes[scene] ?: getString(
            if (compose) R.string.session_replay_compose_gallery else R.string.session_replay_gallery
        )
        val root = column()
        root.setBackgroundColor(paper)
        if (scene == "native-custom") {
            supportActionBar?.setBackgroundDrawable(ColorDrawable(ink))
        } else if (scene != "compose-origin") {
            root.addView(label(title, Color.WHITE, ink).apply {
                setTypeface(typeface, Typeface.BOLD)
                textSize = 18f
            }, MATCH_PARENT, dp(54))
        }
        val content = when {
            scene == null -> gallery(compose)
            scene == "windows" -> windows()
            scene == "webview" || scene == "webview-x5" -> hybrid(scene == "webview-x5")
            compose -> composeScene(this, scene)
            else -> nativeScene(this, scene)
        }
        root.addView(content, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        setContentView(root)
    }

    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

    private fun label(value: CharSequence, foreground: Int, background: Int) =
        TextView(this).apply {
            text = value
            setTextColor(foreground)
            setBackgroundColor(background)
            gravity = Gravity.CENTER
            textSize = 16f
        }

    private fun isComposeScene(key: String) = key.startsWith("compose-")

    private fun gallery(compose: Boolean): View {
        val list = column()
        val menuScenes = scenes.filterKeys { isComposeScene(it) == compose }
        menuScenes.entries.forEachIndexed { index, (key, name) ->
            val row = Button(this).apply {
                text = "${(index + 1).toString().padStart(2, '0')}     $name"
                isAllCaps = false
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(20), 0, dp(20), 0)
                setTextColor(ink)
                setBackgroundColor(Color.WHITE)
                setOnClickListener {
                    startActivity(Intent(context, ReplayGalleryActivity::class.java).putExtra("scene", key))
                }
            }
            list.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, dp(52)).apply { topMargin = dp(2) })
        }
        return ScrollView(this).apply { addView(list, MATCH_PARENT, WRAP_CONTENT) }
    }

    private fun windows() = column().apply {
        setPadding(dp(16), dp(20), dp(16), 0)
        addView(FrameLayout(context).apply {
            addView(label("Text underneath", Color.WHITE, ink), MATCH_PARENT, MATCH_PARENT)
            addView(label("Opaque layer", Color.WHITE, blue), FrameLayout.LayoutParams(
                dp(152), dp(64), Gravity.CENTER
            ))
            addView(label("Translucent", Color.WHITE, 0xAA008276.toInt()), FrameLayout.LayoutParams(
                dp(108), dp(64), Gravity.END or Gravity.BOTTOM
            ))
        }, MATCH_PARENT, dp(156))
        fun action(name: String, callback: (View) -> Unit) {
            addView(Button(context).apply {
                text = name
                isAllCaps = false
                setOnClickListener(callback)
            }, MATCH_PARENT, dp(64))
        }
        action("Open dialog") {
            AlertDialog.Builder(this@ReplayGalleryActivity)
                .setTitle("Route updated").setMessage("You walked 6 km.")
                .setPositiveButton("Done", null).show()
        }
        action("Open popup") {
            popup = PopupWindow(label("Current route", Color.WHITE, ink), dp(218), dp(90), true)
                .apply {
                    setBackgroundDrawable(ColorDrawable(ink))
                    isOutsideTouchable = true
                    showAsDropDown(it)
                }
        }
        action("Show toast") { Toast.makeText(context, "Route saved", Toast.LENGTH_LONG).show() }
    }

    private fun hybrid(useX5: Boolean) = column().apply {
        addView(label("Native header · Route overview", blue, Color.WHITE), MATCH_PARENT, dp(62))
        val page = if (useX5) {
            TCWebView(context).also { x5 = it }
        } else {
            WebView(context).also { webView = it }
        }
        addView(page, MATCH_PARENT, dp(248))
        addView(label("Native footer · Route details", Color.WHITE, ink), MATCH_PARENT, dp(62))

        // Let the new Activity and WebView finish layout before binding the bridge.
        // A cached script can otherwise record the previous View ID or a 0 x 0 viewport.
        val html = resources.assets.open("replay_gallery.html").bufferedReader().use { it.readText() }
        OneShotPreDrawListener.add(page) {
            FTAutoTrack.loadDataWithBaseURL(
                page, "https://appassets.androidplatform.net/assets/replay_gallery.html",
                html, "text/html", "UTF-8", null
            )
        }
    }

    override fun onDestroy() {
        popup?.dismiss()
        x5?.let {
            (it.parent as? LinearLayout)?.removeView(it)
            it.destroy()
        }
        webView?.let {
            (it.parent as? LinearLayout)?.removeView(it)
            it.destroy()
        }
        super.onDestroy()
    }
}
