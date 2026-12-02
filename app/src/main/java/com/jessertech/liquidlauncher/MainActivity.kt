package com.jessertech.liquidlauncher

import android.app.Activity
import android.app.AlertDialog
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.webkit.WebViewAssetLoader
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap

private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

class MainActivity : Activity() {

    companion object {
        private const val HOST_ID = 1024
        private const val REQ_BIND = 101
        private const val REQ_CONFIGURE = 102
        private const val PREFS = "launcher_prefs"
        private const val KEY_WIDGETS = "widget_ids"
    }

    private lateinit var webView: WebView
    private lateinit var widgetScroll: ScrollView
    private lateinit var widgetList: LinearLayout
    private lateinit var widgetHost: AppWidgetHost
    private lateinit var widgetManager: AppWidgetManager

    private val widgetViews = LinkedHashMap<Int, AppWidgetHostView>()
    private val iconCache = ConcurrentHashMap<String, ByteArray>()
    private val prefs by lazy { getSharedPreferences(PREFS, MODE_PRIVATE) }

    private var insetTop = 0
    private var insetBottom = 0
    private var widgetsAllowed = false
    private var pendingWidgetId = -1
    private var pendingProvider: AppWidgetProviderInfo? = null
    private var receiverRegistered = false

    private val density: Float get() = resources.displayMetrics.density
    private fun dp(v: Int): Int = (v * density).toInt()
    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private val pkgReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            i?.data?.schemeSpecificPart?.let { iconCache.remove(it) }
            webView.evaluateJavascript("window.loadApps&&loadApps()", null)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)

        widgetManager = AppWidgetManager.getInstance(this)
        widgetHost = AppWidgetHost(this, HOST_ID)

        val root = FrameLayout(this)
        root.setBackgroundColor(Color.TRANSPARENT)

        webView = WebView(this)
        root.addView(webView, FrameLayout.LayoutParams(MATCH, MATCH))

        widgetList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        widgetScroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            visibility = View.GONE
            addView(widgetList, ViewGroup.LayoutParams(MATCH, WRAP))
        }
        root.addView(widgetScroll, FrameLayout.LayoutParams(0, 0))
        setContentView(root)

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            insetTop = bars.top
            insetBottom = maxOf(bars.bottom, ime.bottom)
            pushInsets()
            insets
        }

        setupWebView()

        prefs.getString(KEY_WIDGETS, "")!!
            .split(",")
            .mapNotNull { it.trim().toIntOrNull() }
            .forEach { addWidgetView(it, false) }
        saveWidgets()
    }

    private fun setupWebView() {
        val assetLoader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .addPathHandler("/icons/", WebViewAssetLoader.PathHandler { path -> iconResponse(path) })
            .build()

        webView.apply {
            setBackgroundColor(Color.TRANSPARENT)
            overScrollMode = View.OVER_SCROLL_NEVER
            isVerticalScrollBarEnabled = false
            setOnLongClickListener { true }
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(
                    view: WebView,
                    request: WebResourceRequest
                ): WebResourceResponse? = assetLoader.shouldInterceptRequest(request.url)

                override fun onPageFinished(view: WebView, url: String) {
                    pushInsets()
                    updateWidgetState()
                }
            }
            addJavascriptInterface(Bridge(), "Android")
            loadUrl("https://appassets.androidplatform.net/assets/index.html")
        }
    }

    // ---------- Ikon aplikasi (disajikan ke WebView sebagai /icons/<paket>.png) ----------

    private fun iconResponse(path: String): WebResourceResponse? {
        val pkg = path.removeSuffix(".png")
        var bytes = iconCache[pkg]
        if (bytes == null) {
            bytes = renderIcon(pkg) ?: return null
            iconCache[pkg] = bytes
        }
        return WebResourceResponse("image/png", null, ByteArrayInputStream(bytes))
    }

    private fun renderIcon(pkg: String): ByteArray? = try {
        val d = packageManager.getApplicationIcon(pkg)
        val size = (56 * density).toInt().coerceIn(96, 192)
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, size, size)
        d.draw(Canvas(bmp))
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        bmp.recycle()
        out.toByteArray()
    } catch (e: Exception) {
        null
    }

    private fun pushInsets() {
        val t = insetTop / density
        val b = insetBottom / density
        webView.post { webView.evaluateJavascript("window.setInsets&&setInsets($t,$b)", null) }
    }

    // ---------- Jembatan JS <-> Android ----------

    inner class Bridge {

        @JavascriptInterface
        fun getApps(): String {
            val pm = packageManager
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val arr = JSONArray()
            pm.queryIntentActivities(intent, 0)
                .filter { it.activityInfo.packageName != packageName }
                .map { Triple(it.loadLabel(pm).toString(), it.activityInfo.packageName, it.activityInfo.name) }
                .distinctBy { it.second + "/" + it.third }
                .sortedBy { it.first.lowercase() }
                .forEach { arr.put(JSONObject().put("n", it.first).put("p", it.second).put("c", it.third)) }
            return arr.toString()
        }

        @JavascriptInterface
        fun launch(pkg: String, cls: String) {
            runOnUiThread {
                try {
                    val i = Intent(Intent.ACTION_MAIN)
                        .addCategory(Intent.CATEGORY_LAUNCHER)
                        .setComponent(ComponentName(pkg, cls))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
                    startActivity(i)
                } catch (e: Exception) {
                    toast("Tidak bisa membuka aplikasi")
                }
            }
        }

        @JavascriptInterface
        fun appInfo(pkg: String) {
            runOnUiThread {
                try {
                    startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg"))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                } catch (e: Exception) {
                    toast("Gagal membuka Info Aplikasi")
                }
            }
        }

        @JavascriptInterface
        fun uninstall(pkg: String) {
            runOnUiThread {
                try {
                    startActivity(
                        Intent(Intent.ACTION_DELETE, Uri.parse("package:$pkg"))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                } catch (e: Exception) {
                    toast("Gagal membuka layar uninstall")
                }
            }
        }

        @JavascriptInterface
        fun haptic() {
            runOnUiThread { webView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS) }
        }

        @JavascriptInterface
        fun setBlur(on: Boolean) {
            runOnUiThread {
                if (Build.VERSION.SDK_INT >= 31) {
                    try {
                        window.setBackgroundBlurRadius(if (on) 60 else 0)
                    } catch (e: Exception) {
                    }
                }
            }
        }

        @JavascriptInterface
        fun widgetMenu() {
            runOnUiThread { showWidgetMenu() }
        }

        @JavascriptInterface
        fun setWidgetRect(x: Double, y: Double, w: Double, h: Double, visible: Boolean) {
            runOnUiThread {
                val lp = FrameLayout.LayoutParams((w * density).toInt(), (h * density).toInt())
                lp.leftMargin = (x * density).toInt()
                lp.topMargin = (y * density).toInt()
                widgetScroll.layoutParams = lp
                widgetsAllowed = visible
                updateWidgetState()
            }
        }
    }

    // ---------- Widget ----------

    private fun updateWidgetState() {
        widgetScroll.visibility =
            if (widgetsAllowed && widgetViews.isNotEmpty()) View.VISIBLE else View.GONE
        webView.evaluateJavascript("window.setWidgetCount&&setWidgetCount(${widgetViews.size})", null)
    }

    private fun saveWidgets() {
        prefs.edit().putString(KEY_WIDGETS, widgetViews.keys.joinToString(",")).apply()
    }

    private fun labelOf(info: AppWidgetProviderInfo): String {
        val pkg = info.provider.packageName
        val w = try { info.loadLabel(packageManager) } catch (e: Exception) { null }
        val a = try {
            packageManager.getApplicationInfo(pkg, 0).loadLabel(packageManager).toString()
        } catch (e: Exception) {
            pkg
        }
        return "${w ?: a} · $a"
    }

    private fun showWidgetMenu() {
        val items = if (widgetViews.isEmpty()) arrayOf("Tambah widget")
        else arrayOf("Tambah widget", "Hapus widget")
        AlertDialog.Builder(this)
            .setTitle("Widget")
            .setItems(items) { _, which -> if (which == 0) showWidgetPicker() else showRemovePicker() }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun showWidgetPicker() {
        val providers = widgetManager.installedProviders.sortedBy { labelOf(it).lowercase() }
        if (providers.isEmpty()) {
            toast("Tidak ada widget tersedia")
            return
        }
        val names = providers.map { labelOf(it) }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Pilih widget")
            .setItems(names) { _, which -> startAddWidget(providers[which]) }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun showRemovePicker() {
        val ids = widgetViews.keys.toList()
        val names = ids.map { id ->
            widgetManager.getAppWidgetInfo(id)?.let { labelOf(it) } ?: "Widget $id"
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Hapus widget")
            .setItems(names) { _, which -> removeWidget(ids[which]) }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun removeWidget(id: Int) {
        widgetViews.remove(id)?.let { widgetList.removeView(it) }
        widgetHost.deleteAppWidgetId(id)
        saveWidgets()
        updateWidgetState()
    }

    private fun startAddWidget(info: AppWidgetProviderInfo) {
        val id = widgetHost.allocateAppWidgetId()
        pendingWidgetId = id
        pendingProvider = info
        if (widgetManager.bindAppWidgetIdIfAllowed(id, info.provider)) {
            configureOrAdd(id, info)
        } else {
            val intent = Intent(AppWidgetManager.ACTION_APPWIDGET_BIND)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, info.provider)
            try {
                @Suppress("DEPRECATION")
                startActivityForResult(intent, REQ_BIND)
            } catch (e: Exception) {
                toast("Widget ini tidak bisa ditambahkan")
                cancelPending()
            }
        }
    }

    private fun configureOrAdd(id: Int, info: AppWidgetProviderInfo) {
        if (info.configure != null) {
            try {
                widgetHost.startAppWidgetConfigureActivityForResult(this, id, 0, REQ_CONFIGURE, null)
            } catch (e: Exception) {
                toast("Gagal membuka pengaturan widget")
                cancelPending()
            }
        } else {
            addWidgetView(id, true)
            pendingWidgetId = -1
        }
    }

    private fun cancelPending() {
        if (pendingWidgetId != -1) widgetHost.deleteAppWidgetId(pendingWidgetId)
        pendingWidgetId = -1
        pendingProvider = null
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val id = pendingWidgetId
        val info = pendingProvider
        if (id == -1) return
        when (requestCode) {
            REQ_BIND -> {
                if (resultCode == RESULT_OK && info != null) configureOrAdd(id, info) else cancelPending()
            }
            REQ_CONFIGURE -> {
                if (resultCode == RESULT_OK) {
                    addWidgetView(id, true)
                    pendingWidgetId = -1
                } else {
                    cancelPending()
                }
            }
        }
    }

    private fun addWidgetView(id: Int, persist: Boolean) {
        val info = widgetManager.getAppWidgetInfo(id)
        if (info == null) {
            widgetHost.deleteAppWidgetId(id)
            return
        }
        val hostView = widgetHost.createView(this, id, info)
        hostView.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, dp(24).toFloat())
            }
        }
        hostView.clipToOutline = true
        hostView.addOnLayoutChangeListener { v, l, t, r, b, _, _, _, _ ->
            val w = ((r - l) / density).toInt()
            val h = ((b - t) / density).toInt()
            val k = w * 10000 + h
            if (w > 0 && v.tag != k) {
                v.tag = k
                (v as AppWidgetHostView).updateAppWidgetSize(null, w, h, w, h)
            }
        }
        val height = maxOf(info.minHeight, dp(110))
        val lp = LinearLayout.LayoutParams(MATCH, height).apply { bottomMargin = dp(12) }
        widgetList.addView(hostView, lp)
        widgetViews[id] = hostView
        if (persist) saveWidgets()
        updateWidgetState()
    }

    // ---------- Siklus hidup ----------

    override fun onStart() {
        super.onStart()
        try { widgetHost.startListening() } catch (e: Exception) { }
        val f = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }
        ContextCompat.registerReceiver(this, pkgReceiver, f, ContextCompat.RECEIVER_EXPORTED)
        receiverRegistered = true
        webView.evaluateJavascript("window.loadApps&&loadApps()", null)
    }

    override fun onStop() {
        super.onStop()
        try { widgetHost.stopListening() } catch (e: Exception) { }
        if (receiverRegistered) {
            unregisterReceiver(pkgReceiver)
            receiverRegistered = false
        }
    }

    override fun onResume() {
        super.onResume()
        webView.onResume()
    }

    override fun onPause() {
        super.onPause()
        webView.onPause()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent?.hasCategory(Intent.CATEGORY_HOME) == true) {
            webView.evaluateJavascript("window.goHome&&goHome()", null)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // Launcher tidak boleh tertutup oleh tombol Kembali
        webView.evaluateJavascript("window.handleBack&&handleBack()", null)
    }

    override fun onDestroy() {
        super.onDestroy()
        webView.destroy()
    }
}
