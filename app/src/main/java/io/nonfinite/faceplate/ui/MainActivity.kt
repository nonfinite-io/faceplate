package io.nonfinite.faceplate.ui

import android.app.KeyguardManager
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.WorkerThread
import androidx.core.graphics.createBitmap
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.runtime.getValue
import io.nonfinite.faceplate.KioskApp
import io.nonfinite.faceplate.data.ScreenOffMode
import io.nonfinite.faceplate.device.KioskHost
import io.nonfinite.faceplate.kiosk.HomeGuard
import io.nonfinite.faceplate.screen.ScreenPhase
import io.nonfinite.faceplate.service.KioskService
import io.nonfinite.faceplate.system.Permissions
import io.nonfinite.faceplate.web.KioskWebView
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import android.Manifest
import android.os.Build

/** The kiosk: one full-screen web view, kept on, with the screensaver / dark / message overlays on top. */
class MainActivity : ComponentActivity() {
    private val graph get() = (application as KioskApp).graph
    private val device get() = graph.device
    private lateinit var web: KioskWebView
    private val cameraPermission = MutableStateFlow(false)
    private val settingsTaps = SettingsTapDetector()
    /** The microphone was asked for since wake on sound was last switched on: one question per switching on. */
    private var microphoneAsked = false
    private var swallowingGesture = false

    /** In kiosk mode Back does nothing (Home already comes back here); otherwise it goes back in the page. */
    private val backHandler = object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() {
            if (!graph.settings.settings.value.kioskMode && web.view.canGoBack()) web.view.goBack()
        }
    }

    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
        cameraPermission.value = Permissions.granted(this, Manifest.permission.CAMERA)
        device.refreshPermissions()
        // Android 17: the first load failed without the local network permission; now the dashboard can be reached.
        if (results[Permissions.ACCESS_LOCAL_NETWORK] == true) web.reload()
    }

    private val host = object : KioskHost {
        override fun loadUrl(url: String) = web.load(url)
        override fun reload() = web.reload()
        override fun clearCache() = web.clearCache()
        override fun clearWebStorage() = web.clearWebStorage()
        override fun clearCookies() = web.clearCookies()
        override fun evaluateJavascript(code: String) = web.evaluate(code)
        override fun screenshotJpeg(): ByteArray? = captureWindow()
        override fun moveToBack() { HomeGuard.paused = true; moveTaskToBack(true) }
        override fun restart() = recreate()
        override fun close() { HomeGuard.paused = true; finishAndRemoveTask() }
        override fun launch(intent: Intent): Boolean = runCatching {
            // A screen opened while the tablet is locked stays behind the lock screen, where nobody sees it.
            getSystemService(KeyguardManager::class.java)?.requestDismissKeyguard(this@MainActivity, null)
            startActivity(intent)
        }.onFailure { Log.w(TAG, "can't open ${intent.action}: ${it.message}") }.isSuccess
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideSystemBars()
        web = KioskWebView(this, onPageChanged = device::onPageChanged, onRendererGone = ::recreate)
        device.attach(host)

        cameraPermission.value = Permissions.granted(this, Manifest.permission.CAMERA)
        device.refreshPermissions()
        val soundWake = graph.settings.settings.value.microphoneNeeded
        val wanted = Permissions.wanted(Build.VERSION.SDK_INT, soundWake).filterNot { Permissions.granted(this, it) }
        if (wanted.isNotEmpty()) {
            microphoneAsked = soundWake
            permissionLauncher.launch(wanted.toTypedArray())
        }
        onBackPressedDispatcher.addCallback(this, backHandler)

        // Kiosk mode: home screen + lock task follow the setting.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                graph.settings.settings.map { it.kioskMode }.distinctUntilChanged().collect { enabled ->
                    graph.kiosk.apply(enabled)
                    if (enabled) graph.kiosk.enterLockTask(this@MainActivity) else graph.kiosk.exitLockTask(this@MainActivity)
                }
            }
        }
        // The Home Assistant link (the service with the MQTT bridge) follows its switch.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                graph.settings.settings.map { it.mqttEnabled }.distinctUntilChanged().collect { on ->
                    if (on) KioskService.start(this@MainActivity) else KioskService.stop(this@MainActivity)
                }
            }
        }
        // Front camera: only while wake on movement or motion sensing is on (and permitted, and not paused by power
        // saving, which is why this follows the effective settings). While the camera stream
        // runs it has the camera and feeds the movement detector itself.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                combine(device.power.effective.map { it.cameraWanted && !it.streamReady }, cameraPermission) { on, allowed -> on && allowed }
                    .distinctUntilChanged().collect { on ->
                        if (on) device.ambient.camera.bind(this@MainActivity) else device.ambient.camera.unbind()
                    }
            }
        }
        // Microphone: asked for when wake on sound, sound sensing or the camera stream's sound is switched on (here or
        // from Home Assistant), not before.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                graph.settings.settings.map { it.microphoneNeeded }.distinctUntilChanged().collect { on ->
                    if (!on) {
                        microphoneAsked = false
                    } else if (!microphoneAsked && !Permissions.granted(this@MainActivity, Manifest.permission.RECORD_AUDIO)) {
                        microphoneAsked = true
                        permissionLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
                    }
                }
            }
        }
        // Brightness and the keep-on flag follow the screen phase.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                device.screen.state.collect { s ->
                    window.attributes = window.attributes.apply { screenBrightness = s.brightness }
                    val displayOff = s.phase == ScreenPhase.OFF && graph.settings.settings.value.screenOffMode == ScreenOffMode.DISPLAY_OFF
                    if (displayOff) window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    else window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    web.setPaused(s.phase == ScreenPhase.OFF)
                }
            }
        }

        setContent {
            val camera by cameraPermission.collectAsStateWithLifecycle()
            val microphone by device.microphonePermission.collectAsStateWithLifecycle()
            FaceplateTheme {
                KioskRoot(
                    graph = graph,
                    web = web,
                    cameraPermission = camera,
                    onRequestCamera = { permissionLauncher.launch(arrayOf(Manifest.permission.CAMERA)) },
                    microphonePermission = microphone,
                    onRequestMicrophone = { permissionLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO)) },
                    onExit = { device.openSettings.value = false; HomeGuard.paused = true; finishAndRemoveTask() },
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        device.screen.kioskVisible = true
        device.refreshPermissions()
        device.ambient.start()
        device.onKioskVisible()
    }

    override fun onResume() {
        super.onResume()
        HomeGuard.paused = false
        hideSystemBars()
        device.attach(host)
        device.screen.onResumed()
        getSystemService(KeyguardManager::class.java)?.requestDismissKeyguard(this, null)
        if (graph.settings.settings.value.kioskMode) graph.kiosk.enterLockTask(this)
    }

    override fun onStop() {
        device.screen.kioskVisible = false
        // CameraX closes the camera with the activity; forget the use case so the next start (or a recreate) binds anew
        // and nothing keeps publishing a frozen frame meanwhile.
        device.ambient.camera.unbind()
        device.ambient.stop()
        super.onStop()
    }

    override fun onDestroy() {
        device.detach(host)
        web.destroy()
        super.onDestroy()
    }

    /**
     * A tap on a dark / screensaver screen only wakes it; it isn't passed on to the page. The hidden taps (a few on
     * the spot from the settings, or ten in the top-left corner) open the settings, also from maintenance mode, which
     * otherwise ignores touches.
     */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            val awake = device.screen.state.value.phase == ScreenPhase.AWAKE
            val root = window.decorView
            val s = graph.settings.settings.value
            if (settingsTaps.tap(ev.x, ev.y, root.width, root.height, SystemClock.elapsedRealtime(), s.settingsTapX, s.settingsTapY, s.settingsTaps)) {
                device.openSettings.value = true
            }
            swallowingGesture = !awake || (device.maintenanceMode.value && !device.openSettings.value)
            device.screen.wake("touch")
        }
        if (swallowingGesture) {
            if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) swallowingGesture = false
            return true
        }
        return super.dispatchTouchEvent(ev)
    }

    /** What is on the window right now, as JPEG (Home Assistant's screenshot image entity). Worker thread, blocks briefly. */
    @WorkerThread
    private fun captureWindow(): ByteArray? {
        // PixelCopy answers on the main thread, so this must run on another one (the MQTT bridge's).
        if (Looper.myLooper() == Looper.getMainLooper()) {
            Log.w(TAG, "screenshot requested on the main thread")
            return null
        }
        val (width, height) = onMainBlocking { window.decorView.let { if (it.isAttachedToWindow) it.width to it.height else null } } ?: return null
        if (width <= 0 || height <= 0) return null
        val bitmap = createBitmap(width, height)
        val done = CountDownLatch(1)
        var ok = false
        PixelCopy.request(window, bitmap, { result -> ok = result == PixelCopy.SUCCESS; done.countDown() }, Handler(Looper.getMainLooper()))
        if (!done.await(3, TimeUnit.SECONDS) || !ok) return null
        val out = ByteArrayOutputStream()
        // JPEG: a Mosquitto broker drops packets over 2 MB by default, which a full-size PNG can exceed.
        bitmap.compress(Bitmap.CompressFormat.JPEG, SCREENSHOT_QUALITY, out)
        bitmap.recycle()
        return out.toByteArray()
    }

    /** Runs [block] on the main thread and waits for its result (at most two seconds). */
    private fun <T> onMainBlocking(block: () -> T?): T? {
        val task = FutureTask(Callable { block() })
        Handler(Looper.getMainLooper()).post(task)
        return runCatching { task.get(2, TimeUnit.SECONDS) }.getOrNull()
    }

    private fun hideSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    companion object {
        private const val TAG = "MainActivity"
        private const val SCREENSHOT_QUALITY = 70
    }
}
