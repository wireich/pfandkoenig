package de.pfandkoenig.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.MediaStore
import android.provider.Settings
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate

class MainActivity : ComponentActivity(), SensorEventListener {

    private lateinit var web: WebView
    private val ui = Handler(Looper.getMainLooper())
    private var ready = false
    private var delivering = false
    private var latest = -1f
    private var recorded = -1f
    private var resumed = false
    private var fileCb: ValueCallback<Array<Uri>>? = null
    private var photoUri: Uri? = null

    private val perms = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { startCounting() }

    private val pick = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        fileCb?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(r.resultCode, r.data))
        fileCb = null
    }

    private val shoot = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val u = photoUri
        fileCb?.onReceiveValue(if (r.resultCode == RESULT_OK && u != null) arrayOf(u) else null)
        fileCb = null
    }

    // alle 3 Sekunden: neue Schritte ans Spiel geben
    private val tick = object : Runnable {
        override fun run() {
            recordNow()
            deliver()
            Notifier.check(this@MainActivity)
            ui.postDelayed(this, 3000)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.parseColor("#2A1D14")
        window.navigationBarColor = Color.parseColor("#2A1D14")
        Notifier.channels(this)

        web = WebView(this)
        web.setBackgroundColor(Color.parseColor("#ECDCBC"))
        setContentView(web)
        with(web.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            cacheMode = if (online()) WebSettings.LOAD_DEFAULT else WebSettings.LOAD_CACHE_ELSE_NETWORK
            mediaPlaybackRequiresUserGesture = false
        }
        web.addJavascriptInterface(Bridge(), "PfandNative")
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) {
                ready = url.startsWith("http")
                deliver()
            }

            override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean {
                if (req.url.host == Uri.parse(BuildConfig.GAME_URL).host) return false
                try { startActivity(Intent(Intent.ACTION_VIEW, req.url)) } catch (e: Exception) {}
                return true
            }

            override fun onReceivedError(view: WebView, req: WebResourceRequest, err: WebResourceError) {
                if (req.isForMainFrame) {
                    ready = false
                    view.loadDataWithBaseURL(null, OFFLINE, "text/html", "utf-8", null)
                }
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(v: WebView, cb: ValueCallback<Array<Uri>>, p: FileChooserParams): Boolean {
                fileCb?.onReceiveValue(null)
                fileCb = cb
                try {
                    if (p.isCaptureEnabled) {
                        val dir = File(cacheDir, "fotos").apply { mkdirs() }
                        val u = FileProvider.getUriForFile(this@MainActivity, "$packageName.files", File(dir, "selfie.jpg"))
                        photoUri = u
                        val i = Intent(MediaStore.ACTION_IMAGE_CAPTURE)
                            .putExtra(MediaStore.EXTRA_OUTPUT, u)
                            .putExtra("android.intent.extras.CAMERA_FACING", 1)
                            .putExtra("android.intent.extras.LENS_FACING_FRONT", 1)
                            .putExtra("android.intent.extra.USE_FRONT_CAMERA", true)
                            .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        shoot.launch(i)
                    } else {
                        pick.launch(p.createIntent())
                    }
                } catch (e: Exception) {
                    fileCb?.onReceiveValue(null); fileCb = null
                    return false
                }
                return true
            }
        }
        web.loadUrl(BuildConfig.GAME_URL)

        askPermissions()
        StepWorker.schedule(this)
        checkUpdate()
    }

    private fun granted(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun askPermissions() {
        val need = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 29 && !granted(Manifest.permission.ACTIVITY_RECOGNITION)) need += Manifest.permission.ACTIVITY_RECOGNITION
        if (Build.VERSION.SDK_INT >= 33 && !granted(Manifest.permission.POST_NOTIFICATIONS)) need += Manifest.permission.POST_NOTIFICATIONS
        if (need.isEmpty()) startCounting() else perms.launch(need.toTypedArray())
    }

    private fun sensor(): Sensor? = getSystemService(SensorManager::class.java).getDefaultSensor(Sensor.TYPE_STEP_COUNTER)

    private fun startCounting() {
        if (!StepService.allowed(this)) {
            Toast.makeText(this, "Ohne die Erlaubnis „Körperliche Aktivität“ kann Pfandkönig keine Schritte zählen.", Toast.LENGTH_LONG).show()
            return
        }
        if (sensor() == null) {
            Toast.makeText(this, "Dieses Handy hat leider keinen Schrittzähler.", Toast.LENGTH_LONG).show()
            return
        }
        listen()
        StepService.apply(this)
    }

    private fun listen() {
        val s = sensor() ?: return
        if (!resumed || !StepService.allowed(this)) return
        val sm = getSystemService(SensorManager::class.java)
        sm.unregisterListener(this)
        sm.registerListener(this, s, SensorManager.SENSOR_DELAY_UI)
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        Notifier.foreground = true
        StepStore.prefs(this).edit().putString("opened", LocalDate.now().toString()).apply()
        listen()
        ui.removeCallbacks(tick)
        ui.post(tick)
    }

    override fun onPause() {
        resumed = false
        Notifier.foreground = false
        try { getSystemService(SensorManager::class.java).unregisterListener(this) } catch (e: Exception) {}
        ui.removeCallbacks(tick)
        recordNow()
        deliver()
        super.onPause()
    }

    override fun onSensorChanged(e: SensorEvent) { latest = e.values[0] }
    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    private fun recordNow() {
        if (latest >= 0 && latest != recorded) {
            StepStore.record(this, latest)
            recorded = latest
        }
    }

    /** Gesammelte Schritte ans Spiel übergeben; erst löschen, wenn das Spiel sie gespeichert hat. */
    private fun deliver() {
        if (!ready || delivering) return
        val arr = StepStore.pending(this)
        if (arr.length() == 0) return
        val k = arr.length()
        delivering = true
        web.evaluateJavascript("(window.pfandIn?window.pfandIn($arr):false)") { r ->
            if (r == "true") StepStore.drop(this, k)
            delivering = false
        }
    }

    private fun online(): Boolean {
        val cm = getSystemService(ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun openBattery() {
        val pm = getSystemService(PowerManager::class.java)
        if (pm.isIgnoringBatteryOptimizations(packageName)) {
            Toast.makeText(this, "Akku-Sparen ist für Pfandkönig schon aus. Passt!", Toast.LENGTH_LONG).show()
            return
        }
        try {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        } catch (e: Exception) {
            try { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } catch (e2: Exception) {}
        }
    }

    /** Einmal am Tag: Gibt es eine neue App-Version auf GitHub? (Das Spiel selbst aktualisiert sich von allein.) */
    private fun checkUpdate() {
        val p = StepStore.prefs(this)
        val today = LocalDate.now().toString()
        if (p.getString("upd", "") == today) return
        Thread {
            try {
                val c = URL("https://api.github.com/repos/${BuildConfig.REPO}/releases/latest").openConnection() as HttpURLConnection
                c.connectTimeout = 8000; c.readTimeout = 8000
                c.setRequestProperty("Accept", "application/vnd.github+json")
                val txt = c.inputStream.bufferedReader().readText()
                val tag = JSONObject(txt).optString("tag_name")
                val nr = tag.removePrefix("app-").toIntOrNull() ?: return@Thread
                p.edit().putString("upd", today).apply()
                if (nr > BuildConfig.BUILD_NR) ui.post {
                    if (isFinishing) return@post
                    AlertDialog.Builder(this)
                        .setTitle("Neue App-Version")
                        .setMessage("Es gibt eine neue Version der Pfandkönig-App. Dein Spielstand bleibt erhalten.")
                        .setPositiveButton("Jetzt laden") { _, _ ->
                            try {
                                startActivity(Intent(Intent.ACTION_VIEW,
                                    Uri.parse("https://github.com/${BuildConfig.REPO}/releases/latest/download/Pfandkoenig.apk")))
                            } catch (e: Exception) {}
                        }
                        .setNegativeButton("Später", null)
                        .show()
                }
            } catch (e: Exception) {
            }
        }.start()
    }

    inner class Bridge {
        @JavascriptInterface
        fun sync() {
            ui.post {
                listen()
                ui.postDelayed({ recordNow(); deliver() }, 1500)
            }
        }

        @JavascriptInterface
        fun update(json: String) {
            val p = StepStore.prefs(this@MainActivity)
            val old = p.getBoolean("bg", true)
            val bg = try { JSONObject(json).optJSONObject("notif")?.optBoolean("bg", true) ?: true } catch (e: Exception) { true }
            p.edit().putString("info", json).putLong("infoT", System.currentTimeMillis()).putBoolean("bg", bg).commit()
            if (bg != old) ui.post { StepService.apply(this@MainActivity) }
        }

        @JavascriptInterface
        fun battery() { ui.post { openBattery() } }

        @JavascriptInterface
        fun version(): String = BuildConfig.VERSION_NAME
    }

    companion object {
        private val OFFLINE = """
            <html><head><meta name="viewport" content="width=device-width,initial-scale=1"></head>
            <body style="background:#ECDCBC;font-family:sans-serif;color:#2A1D14;padding:30px;text-align:center">
            <h2>Kein Internet</h2>
            <p>Pfandkönig braucht beim ersten Start einmal Internet. Deine Schritte werden trotzdem gezählt.</p>
            <p><a href="${BuildConfig.GAME_URL}" style="display:inline-block;background:#2F9A5C;color:#fff;padding:12px 20px;border-radius:10px;text-decoration:none">Nochmal versuchen</a></p>
            </body></html>
        """.trimIndent()
    }
}
