package jp.nuits.echomuse.ui

import android.Manifest
import jp.nuits.echomuse.R
import android.app.Activity
import android.app.AlertDialog
import android.app.KeyguardManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewOutlineProvider
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import jp.nuits.echomuse.service.ChatAction
import jp.nuits.echomuse.service.ChatTargets
import jp.nuits.muse.protocol.CommandFailure
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import jp.nuits.echomuse.audio.IrodoriHealthResult
import jp.nuits.echomuse.audio.IrodoriTtsConfig
import jp.nuits.echomuse.service.CallPhase
import jp.nuits.echomuse.service.CommandPermissions
import jp.nuits.echomuse.service.DeckAction
import jp.nuits.echomuse.service.DeckConfig
import jp.nuits.echomuse.service.DeckResult
import jp.nuits.echomuse.service.EchoMuseRuntime
import jp.nuits.echomuse.service.EchoMuseService
import jp.nuits.echomuse.service.EchoMuseUiState
import jp.nuits.echomuse.service.ErrorSeverity
import jp.nuits.echomuse.service.MediaAccessService
import jp.nuits.echomuse.service.NightDimBrightness
import jp.nuits.echomuse.service.NightDimMode
import jp.nuits.echomuse.service.ScreenStage
import jp.nuits.echomuse.service.WeatherKind
import jp.nuits.echomuse.service.WeatherLocation
import jp.nuits.muse.protocol.AvatarAssets
import jp.nuits.muse.protocol.GadgetStateStore
import jp.nuits.muse.wakeword.WakeSensitivity
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.PI
import kotlin.math.sin

class PerimeterFrameView(context: android.content.Context) : View(context) {
    enum class SignalMode {
        OFF,
        CONNECTING,
        LISTENING,
        THINKING,
        SPEAKING,
        WARNING,
        ERROR,
    }

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val sweepPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val rect = RectF()
    private val strokeWidthPx = dp(9f)
    private var mode: SignalMode = SignalMode.OFF
    private var dimFactor: Float = 1f
    private var countdownEnd = 0L
    private val border = Path()
    private val remainingBorder = Path()
    private val measure = PathMeasure()
    private var phaseStartMs = System.currentTimeMillis()

    fun setCountdown(seconds: Int) {
        if (seconds == 0 && countdownEnd == 0L) return
        if (seconds > 0 && countdownEnd != 0L) return
        countdownEnd = if (seconds == 0) 0L else android.os.SystemClock.uptimeMillis() + seconds * 1000L
        invalidate()
    }

    fun setSignal(newMode: SignalMode, nightDim: Boolean) {
        val changed = mode != newMode || dimFactor != (if (nightDim) 0.55f else 1f)
        mode = newMode
        dimFactor = if (nightDim) 0.55f else 1f
        if (changed) {
            phaseStartMs = System.currentTimeMillis()
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (mode == SignalMode.OFF) return

        val now = System.currentTimeMillis()
        val t = (now - phaseStartMs) / 1000.0
        val half = strokeWidthPx / 2f
        rect.set(half, half, width - half, height - half)

        val baseColor = when (mode) {
            SignalMode.OFF -> return
            SignalMode.CONNECTING -> 0xFF38BDF8.toInt()
            SignalMode.LISTENING -> 0xFF00D4FF.toInt()
            SignalMode.THINKING -> 0xFFA78BFA.toInt()
            SignalMode.SPEAKING -> 0xFF34D399.toInt()
            SignalMode.WARNING -> 0xFFF59E0B.toInt()
            SignalMode.ERROR -> 0xFFEF4444.toInt()
        }

        val pulse = when (mode) {
            SignalMode.CONNECTING -> (0.45 + 0.55 * (0.5 + 0.5 * sin(t * 2 * PI / 1.4))).toFloat()
            SignalMode.SPEAKING -> (0.65 + 0.35 * (0.5 + 0.5 * sin(t * 2 * PI / 0.9))).toFloat()
            SignalMode.THINKING -> 0.55f
            else -> 0.95f
        }
        val alpha = (255 * pulse * dimFactor).toInt().coerceIn(40, 255)
        strokePaint.strokeWidth = strokeWidthPx
        strokePaint.color = (baseColor and 0x00FFFFFF) or (alpha shl 24)
        if (countdownEnd != 0L && mode == SignalMode.LISTENING) {
            val fraction = ((countdownEnd - android.os.SystemClock.uptimeMillis()) / 5000f).coerceIn(0f, 1f)
            border.rewind()
            border.addRoundRect(rect, dp(10f), dp(10f), Path.Direction.CW)
            measure.setPath(border, true)
            remainingBorder.rewind()
            measure.getSegment(0f, measure.length * fraction, remainingBorder, true)
            strokePaint.color = 0x40FFD38A
            canvas.drawPath(border, strokePaint)
            strokePaint.color = 0xFFFFD38A.toInt()
            canvas.drawPath(remainingBorder, strokePaint)
            if (fraction > 0f) postInvalidateDelayed(33L)
            return
        }
        canvas.drawRoundRect(rect, dp(10f), dp(10f), strokePaint)

        if (mode == SignalMode.THINKING) {
            val cycle = ((t % 1.2) / 1.2).toFloat()
            val pos = if (cycle < 0.5f) cycle * 2f else (1f - cycle) * 2f
            val bandW = width * 0.28f
            val left = pos * (width - bandW)
            sweepPaint.color = (0xFFC4B5FD.toInt() and 0x00FFFFFF) or ((240 * dimFactor).toInt() shl 24)
            canvas.drawRoundRect(left, 0f, left + bandW, strokeWidthPx * 1.15f, dp(4f), dp(4f), sweepPaint)
        }

        if (mode == SignalMode.CONNECTING || mode == SignalMode.THINKING || mode == SignalMode.SPEAKING) {
            postInvalidateDelayed(33L)
        }
    }

    private fun dp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)
}

class StageVisualizerView(context: android.content.Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private var phase: CallPhase = CallPhase.LISTENING
    private var smoothedLevel = 0.15f

    fun updateState(callPhase: CallPhase, micRms: Int) {
        phase = callPhase
        val norm = (micRms / 1800f).coerceIn(0.08f, 1.0f)
        smoothedLevel = smoothedLevel * 0.55f + norm * 0.45f
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val t = System.currentTimeMillis() / 1000.0

        when (phase) {
            CallPhase.LISTENING -> {
                paint.color = Color.WHITE
                val barW = dp(9f)
                val gap = dp(9f)
                val maxH = dp(112f).coerceAtMost(height * 0.78f)
                val minH = dp(22f)
                val weights = floatArrayOf(0.55f, 0.85f, 1.0f, 0.82f, 0.52f)
                val totalW = weights.size * barW + (weights.size - 1) * gap
                var x = cx - totalW / 2f
                for (i in weights.indices) {
                    val wave = (0.85 + 0.15 * sin(t * 7.0 + i * 0.9)).toFloat()
                    val h = (minH + (maxH - minH) * smoothedLevel * weights[i] * wave).coerceIn(minH, maxH)
                    canvas.drawRoundRect(x, cy - h / 2f, x + barW, cy + h / 2f, barW / 2f, barW / 2f, paint)
                    x += barW + gap
                }
                postInvalidateDelayed(40L)
            }
            CallPhase.THINKING -> {
                val r = dp(12f)
                val gap = dp(34f)
                for (i in -1..1) {
                    val pulse = (0.35 + 0.65 * (0.5 + 0.5 * sin(t * 5.0 - i * 0.85))).toFloat()
                    val alpha = (255 * pulse).toInt().coerceIn(60, 255)
                    paint.color = (0xFFA78BFA.toInt() and 0x00FFFFFF) or (alpha shl 24)
                    val radius = r * (0.8f + 0.3f * pulse)
                    canvas.drawCircle(cx + i * gap, cy, radius, paint)
                }
                postInvalidateDelayed(40L)
            }
            else -> {
                val r = dp(24f)
                val pulse = (0.45 + 0.55 * (0.5 + 0.5 * sin(t * 4.0))).toFloat()
                paint.color = (0xFF38BDF8.toInt() and 0x00FFFFFF) or ((220 * pulse).toInt() shl 24)
                canvas.drawCircle(cx, cy, r * (0.85f + 0.2f * pulse), paint)
                postInvalidateDelayed(40L)
            }
        }
    }

    private fun dp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)
}

class MainActivity : Activity() {
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var clockJob: Job? = null

    private lateinit var rootFrame: FrameLayout
    private var commandBanner: TextView? = null
    private lateinit var perimeterView: PerimeterFrameView
    private lateinit var dimScrimView: View

    private lateinit var standbyContainer: FrameLayout
    private lateinit var suspendedPanel: FrameLayout
    private lateinit var callContainer: FrameLayout
    private lateinit var setupContainer: FrameLayout
    private lateinit var settingsOverlay: FrameLayout
    private lateinit var deckOverlay: FrameLayout
    private lateinit var deckContentLayer: FrameLayout
    private lateinit var deckStatusText: TextView
    private var deckLastTouchMs = 0L
    private var deckNextShiftMs = 0L
    private var deckShiftIndex = 0

    private lateinit var micState: TextView
    private lateinit var walk: StandbyMotion
    private lateinit var clockTextView: TextView
    private lateinit var dateTextView: TextView
    private lateinit var standbyBgBase: ImageView
    private lateinit var standbyBgFade: ImageView
    private var currentStandbyScene: StandbyScene? = null
    private lateinit var standbyPeekView: MioPeekView
    private lateinit var standbyAvatarVeil: View
    private lateinit var pinnedNoticeView: TextView
    private lateinit var weatherCard: LinearLayout
    private lateinit var weatherNowIcon: ImageView
    private lateinit var weatherNowTemp: TextView
    private lateinit var weatherNowDetail: TextView
    private lateinit var weatherCityText: TextView
    private data class WeatherSlotViews(
        val time: TextView,
        val icon: ImageView,
        val temp: TextView,
        val precip: TextView,
    )
    private lateinit var weatherSlotViews: List<WeatherSlotViews>
    private lateinit var standbyNightBtn: TextView
    private lateinit var standbyPrimaryCard: FrameLayout
    private lateinit var standbyAvatarImage: ImageView
    private lateinit var standbyAvatarVideo: TextureView
    private lateinit var standbyPrimaryTitle: TextView

    private lateinit var callHeaderText: TextView
    private lateinit var callLiveVideoView: TextureView
    private lateinit var callLiveVideoCover: View
    private lateinit var callAvatarImage: ImageView
    private lateinit var stageVisualizer: StageVisualizerView
    private lateinit var captionScrollView: ScrollView
    private lateinit var captionTextView: TextView
    private lateinit var jumpLatestBtn: TextView
    private lateinit var bargeInBtn: TextView
    private lateinit var callTypeBtn: FrameLayout
    private lateinit var callName: TextView
    private lateinit var callMode: TextView

    private var loadedStillKey: String? = null
    private var loadedStillBitmap: Bitmap? = null
    private lateinit var callAvatarVideo: TextureView
    private var clipPlayer: MediaPlayer? = null
    private var clipTarget: TextureView? = null
    private var playingClip: File? = null
    private var playingAssets: AvatarAssets? = null
    private var resumed = false
    private var callLiveSurface: Surface? = null
    private var lastLiveVideoW: Int = 0
    private var lastLiveVideoH: Int = 0

    private lateinit var setupStepHeader: TextView
    private lateinit var setupCloseBtn: TextView
    private lateinit var setupTitle: TextView
    private lateinit var setupStatus: TextView
    private lateinit var setupPrimaryBtn: TextView
    private lateinit var setupSecondaryBtn: TextView
    private lateinit var setupHelpTitle: TextView
    private lateinit var setupHelp: TextView

    private lateinit var tokenStatus: TextView
    private lateinit var pairStatus: TextView
    private lateinit var weatherLocationStatus: TextView
    private lateinit var deckStatus: TextView
    private lateinit var wakeSwitch: android.widget.Switch
    private lateinit var peekSwitch: android.widget.Switch
    private lateinit var chatButton: TextView
    private lateinit var chatLabel: TextView
    private var chatDialog: AlertDialog? = null
    private lateinit var modeButtons: List<TextView>
    private lateinit var sensitivityButtons: Map<WakeSensitivity, TextView>

    private var userScrolledUp = false
    private var lastAutoScrollResetJob: Job? = null
    private var lastRenderedTranscript = ""

    companion object {
        private const val PEEK_VIEW_WIDTH = 316
        private const val PEEK_VIEW_HEIGHT = 440
        private val TIME_FMT = DateTimeFormatter.ofPattern("HH:mm")
        private const val REQ_PERMISSIONS = 2001
        private const val DECK_IDLE_TIMEOUT_MS = 25L * 60_000L
        private const val DECK_SHIFT_INTERVAL_MS = 30_000L
        private val DECK_SHIFTS = listOf(4f to -3f, -3f to 4f, 3f to 3f, -4f to -4f)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ensureScreenUnlockedAndAwake()

        EchoMuseRuntime.initialize(this)
        EchoMuseService.start(this)

        buildLayout()
        applyImmersiveFullscreen()
        window.decorView.post { applyImmersiveFullscreen() }
        requestRuntimePermissionsIfNeeded()

        uiScope.launch {
            EchoMuseRuntime.state.collect { st ->
                renderState(st)
            }
        }
        clockJob = uiScope.launch {
            while (isActive) {
                updateClockText()
                walk.tick(standbyContainer.isShown && hasWindowFocus() &&
                    settingsOverlay.visibility != View.VISIBLE &&
                    deckOverlay.visibility != View.VISIBLE,
                    EchoMuseRuntime.state.value.nightDimEnabled)
                tickDeckProtection()
                tickStandbyPeek()
                delay(1000L)
            }
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        ensureScreenUnlockedAndAwake()
        applyImmersiveFullscreen()
    }

    private fun ensureScreenUnlockedAndAwake() {
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        getSystemService(KeyguardManager::class.java)?.requestDismissKeyguard(this, null)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        renderState(EchoMuseRuntime.state.value)
        applyImmersiveFullscreen()
        EchoMuseRuntime.refreshPermissions()
        val permissions = EchoMuseRuntime.commandPermissions
        permissions.openSettings = ::openCommandSettings
        val command = permissions.takeOnReturn() ?: return
        uiScope.launch {
            val message = withContext(Dispatchers.IO) {
                command.retry(SystemClock.elapsedRealtime(), this@MainActivity) { name, params, owner ->
                    EchoMuseRuntime.executeDeviceCommand(name, params, owner)
                }
            }
            showCommandResult(message)
        }
    }

    private fun openCommandSettings(command: CommandPermissions.Pending): Boolean {
        val intent = if (command.brightness) {
            Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:$packageName"))
        } else {
            Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).putExtra(
                Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                ComponentName(this, MediaAccessService::class.java).flattenToString(),
            )
        }
        return try {
            startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    private fun showCommandResult(message: String) {
        commandBanner?.let { rootFrame.removeView(it) }
        val banner = label(message, 23, true).apply {
            setTextColor(ink)
            background = roundedBg(mint, 25f)
            setPadding(24, 12, 24, 12)
            maxWidth = 864
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        commandBanner = banner
        val layout = FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
        layout.bottomMargin = 32
        rootFrame.addView(banner, layout)
        banner.postDelayed({
            if (commandBanner === banner) {
                rootFrame.removeView(banner)
                commandBanner = null
            }
        }, 5_000L)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        applyImmersiveFullscreen()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyImmersiveFullscreen()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (::deckOverlay.isInitialized && deckOverlay.visibility == View.VISIBLE) {
            closeDeckOverlay()
            return
        }
        if (::settingsOverlay.isInitialized && settingsOverlay.visibility == View.VISIBLE) {
            closeSettingsOverlay()
            return
        }
        val st = EchoMuseRuntime.state.value
        when (st.effectiveStage) {
            ScreenStage.CALL -> {
                EchoMuseRuntime.hangupCall("back_button")
                return
            }
            ScreenStage.SETUP -> {
                if (st.setupOverrideStep != null && st.hasSdkToken && st.isPaired) {
                    EchoMuseRuntime.openSetupStep(null)
                    return
                }
            }
            ScreenStage.STANDBY -> {
                // Ignore Back on STANDBY so the resident display never leaves the screen.
                return
            }
        }
        @Suppress("DEPRECATION")
        super.onBackPressed()
    }

    override fun onPause() {
        EchoMuseRuntime.commandPermissions.openSettings = null
        resumed = false
        super.onPause()
        walk.stop()
        if (::standbyPeekView.isInitialized && standbyPeekView.isActive) {
            standbyPeekView.hideImmediately()
        }
        setStandbyCircleAvatarHidden(hidden = false, animate = false)
        releaseClip()
    }

    override fun onDestroy() {
        releaseClip()
        EchoMuseRuntime.attachVideoSurface(null)
        callLiveSurface?.release()
        callLiveSurface = null
        clockJob?.cancel()
        chatDialog?.dismiss()
        uiScope.cancel()
        super.onDestroy()
    }

    private fun applyImmersiveFullscreen() {
        window.insetsController?.let { ctrl ->
            ctrl.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
            ctrl.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    private fun requestRuntimePermissionsIfNeeded() {
        val required = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(Manifest.permission.BLUETOOTH_ADVERTISE)
                add(Manifest.permission.BLUETOOTH_CONNECT)
            }
        }
        val needed = required.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }

        if (needed.isNotEmpty()) {
            requestPermissions(needed.toTypedArray(), REQ_PERMISSIONS)
        } else {
            EchoMuseRuntime.refreshPermissions()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        EchoMuseRuntime.refreshPermissions()
    }

    private fun buildLayout() {
        rootFrame = FrameLayout(this).apply {
            setBackgroundColor(0xFF11172E.toInt())
        }

        standbyContainer = buildStandbyLayout()
        callContainer = buildCallLayout()
        setupContainer = buildSetupLayout()
        suspendedPanel = buildSuspendedLayout()
        settingsOverlay = buildSettingsOverlay()
        deckOverlay = buildDeckOverlay()

        perimeterView = PerimeterFrameView(this)
        dimScrimView = View(this).apply {
            setBackgroundColor(0x66000000)
            visibility = View.GONE
            isClickable = false
        }

        rootFrame.addView(standbyContainer, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        rootFrame.addView(callContainer, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        rootFrame.addView(setupContainer, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        rootFrame.addView(suspendedPanel, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        rootFrame.addView(settingsOverlay, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        rootFrame.addView(deckOverlay, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        rootFrame.addView(perimeterView, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        rootFrame.addView(dimScrimView, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        setContentView(rootFrame)
        updateClockText()
    }

    private val mint = 0xFF9AF4E3.toInt()
    private val ink = 0xFF072E36.toInt()

    private fun label(value: String, size: Int, bold: Boolean = false) = TextView(this).apply {
        text = value
        setTextSize(TypedValue.COMPLEX_UNIT_PX, size.toFloat())
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        includeFontPadding = false
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun TextView.icon(id: Int, size: Int, color: Int = Color.WHITE) {
        val image = getDrawable(id)!!.mutate()
        image.setTint(color)
        image.setBounds(0, 0, size, size)
        compoundDrawablePadding = 10
        setCompoundDrawables(image, null, null, null)
    }

    // Pixel coordinates match the fixed 960x480 Echo Show panel.
    private fun FrameLayout.place(view: View, x: Int, y: Int, w: Int, h: Int) {
        addView(view, FrameLayout.LayoutParams(w, h).apply { leftMargin = x; topMargin = y })
    }

    private fun roundButton(id: Int, description: String, action: () -> Unit) = label("", 1).apply {
        background = roundedBg(0x12FFFFFF, 27f, 0x2BFFFFFF, 1)
        icon(id, 26)
        setPadding(14, 0, 14, 0)
        contentDescription = description
        setOnClickListener { action() }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) walk.touch(true)
        val handled = super.dispatchTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            walk.touch(false)
        }
        return handled
    }

    private fun buildSuspendedLayout() = FrameLayout(this).apply {
        visibility = View.GONE
        addView(ImageView(context).apply {
            setImageResource(R.drawable.lake)
            scaleType = ImageView.ScaleType.CENTER_CROP
        }, MATCH_PARENT, MATCH_PARENT)
        addView(View(context).apply { setBackgroundColor(0xB509152D.toInt()) }, MATCH_PARENT, MATCH_PARENT)
        place(label(getString(R.string.app_name), 24, true).apply {
            icon(R.drawable.ic_wave, 34, mint)
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            maxLines = 1
        }, 36, 24, 240, 54)
        place(roundButton(R.drawable.ic_gear, getString(R.string.cd_settings)) {
            renderSettings(EchoMuseRuntime.state.value)
            settingsOverlay.visibility = View.VISIBLE
        }, 866, 24, 54, 54)
        place(label(getString(R.string.suspended_title), 46, true), 0, 91, 960, 66)
        place(label(getString(R.string.suspended_subtitle), 30), 0, 170, 960, 54)
        place(label("muse.ai", 88, true).apply { setTextColor(mint) }, 0, 230, 960, 114)
        place(label(getString(R.string.suspended_footer), 24), 0, 383, 960, 48)
    }

    private fun buildStandbyLayout() = FrameLayout(this).apply {
        val lake = FrameLayout(context).apply {
            translationX = 55f
            standbyBgBase = ImageView(context).apply {
                setImageResource(R.drawable.lake)
                scaleType = ImageView.ScaleType.FIT_XY
            }
            standbyBgFade = ImageView(context).apply {
                scaleType = ImageView.ScaleType.FIT_XY
                alpha = 0f
            }
            addView(standbyBgBase, MATCH_PARENT, MATCH_PARENT)
            addView(standbyBgFade, MATCH_PARENT, MATCH_PARENT)
        }
        place(lake, -67, -34, 1094, 548)
        val shade = View(context).apply {
            background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(0x000A1536, 0x9E0A1536.toInt(), 0xBB0B1639.toInt()))
            alpha = 0f
        }
        place(shade, 240, 0, 720, 480)
        val panel = FrameLayout(context).apply { clipChildren = false }
        addView(panel, MATCH_PARENT, MATCH_PARENT)
        val brand = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            chatLabel = label(getString(R.string.app_name), 24, true).apply {
                icon(R.drawable.ic_wave, 34, mint)
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                maxWidth = 185
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            addView(chatLabel, LinearLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT))
            micState = label("", 17, true).apply {
                minHeight = 54
                setPadding(12, 0, 12, 0)
                setOnClickListener { standbyPrimaryCard.performClick() }
            }
            addView(micState)
        }
        panel.place(brand, 40, 28, 240, 54)
        val deckBtn = roundButton(R.drawable.ic_deck, getString(R.string.cd_deck)) {
            openDeckOverlay()
        }
        panel.place(deckBtn, 288, 28, 54, 54)
        standbyNightBtn = roundButton(R.drawable.ic_moon_auto, getString(R.string.cd_auto_dim)) { EchoMuseRuntime.cycleNightDimMode() }
        panel.place(standbyNightBtn, 356, 28, 54, 54)
        val gear = roundButton(R.drawable.ic_gear, getString(R.string.cd_settings)) {
            walk.stop()
            renderSettings(EchoMuseRuntime.state.value)
            settingsOverlay.visibility = View.VISIBLE
        }
        panel.place(gear, 424, 28, 54, 54)
        val clock = FrameLayout(context).apply {
            clockTextView = label("", 108).apply {
                typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
                letterSpacing = -0.04f
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
            }
            place(clockTextView, 0, 0, 260, 114)
            dateTextView = label("", 22).apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL }
            place(dateTextView, 262, 16, 182, 38)
            pinnedNoticeView = label("", 15).apply {
                gravity = Gravity.START or Gravity.TOP
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(0xFFD4DAEF.toInt())
            }
            place(pinnedNoticeView, 262, 56, 182, 54)
            weatherCard = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = roundedBg(0x1A0B1639, 22f, 0x33FFFFFF, 1)
                setPadding(16, 14, 16, 14)
                isClickable = true
                setOnClickListener {
                    walk.stop()
                    showWeatherLocationDialog()
                }
                val topRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                weatherNowIcon = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
                topRow.addView(weatherNowIcon, LinearLayout.LayoutParams(48, 48).apply { marginEnd = 10 })
                weatherNowTemp = label("--°", 40, true).apply {
                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                }
                topRow.addView(weatherNowTemp, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = 12 })
                weatherNowDetail = label(getString(R.string.weather_loading), 17).apply {
                    setTextColor(0xFFD4DAEF.toInt())
                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                    maxLines = 2
                    setLineSpacing(3f, 1.0f)
                }
                topRow.addView(weatherNowDetail, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                weatherCityText = label("", 16, true).apply {
                    setTextColor(0xFFB4C1DF.toInt())
                    gravity = Gravity.END or Gravity.CENTER_VERTICAL
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
                topRow.addView(weatherCityText, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = 6 })
                addView(topRow, LinearLayout.LayoutParams(MATCH_PARENT, 62))

                addView(View(context).apply { setBackgroundColor(0x28FFFFFF) },
                    LinearLayout.LayoutParams(MATCH_PARENT, 1).apply { topMargin = 10; bottomMargin = 10 })

                val slotRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                weatherSlotViews = List(5) {
                    val col = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        gravity = Gravity.CENTER_HORIZONTAL
                    }
                    val t = label("--", 16).apply { setTextColor(0xFFB4C1DF.toInt()) }
                    val ic = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
                    val temp = label("--°", 18, true)
                    val pop = label("--%", 15).apply { setTextColor(0xFF7DD3FC.toInt()) }
                    col.addView(t, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
                    col.addView(ic, LinearLayout.LayoutParams(32, 32).apply { topMargin = 2; bottomMargin = 2 })
                    col.addView(temp, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
                    col.addView(pop, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
                    slotRow.addView(col, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                    WeatherSlotViews(t, ic, temp, pop)
                }
                addView(slotRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }
            place(weatherCard, 2, 128, 440, 212)
        }
        panel.place(clock, 35, 96, 444, 350)
        clock.pivotY = 175f
        clock.pivotX = 222f
        val portrait = FrameLayout(context).apply {
            background = roundedBg(0x17FFFFFF, 224f)
        }
        panel.place(portrait, 496, 16, 448, 448)
        val rim = View(context).apply { background = roundedBg(0x75FFFFFF, 214f) }
        portrait.place(rim, 10, 10, 428, 428)
        standbyPrimaryCard = object : FrameLayout(context) {
            override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                if (event.actionMasked == MotionEvent.ACTION_DOWN &&
                    kotlin.math.hypot(event.x - width / 2f, event.y - height / 2f) > width / 2f) return false
                return super.dispatchTouchEvent(event)
            }
        }.apply {
            background = roundedBg(Color.WHITE, 210f)
            outlineProvider = roundedOutline(210f)
            clipToOutline = true
            contentDescription = getString(R.string.cd_talk_with_muse)
        }
        portrait.place(standbyPrimaryCard, 14, 14, 420, 420)
        standbyAvatarImage = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        standbyPrimaryCard.place(standbyAvatarImage, 19, 38, 382, 382)
        standbyAvatarVideo = avatarVideo()
        standbyPrimaryCard.place(standbyAvatarVideo, 19, 38, 382, 382)
        standbyAvatarVeil = View(context).apply {
            setBackgroundColor(Color.WHITE)
            alpha = 0f
            visibility = View.GONE
        }
        standbyPrimaryCard.addView(standbyAvatarVeil, MATCH_PARENT, MATCH_PARENT)
        standbyPrimaryTitle = label("", 23, true).apply {
            setTextColor(ink)
            setPadding(44, 0, 44, 0)
        }
        standbyPrimaryCard.addView(standbyPrimaryTitle, MATCH_PARENT, MATCH_PARENT)
        standbyPeekView = MioPeekView(context).apply {
            contentDescription = getString(R.string.cd_peek_avatar)
            setOnClickListener { triggerShyRetreat() }
        }
        place(standbyPeekView, 0, 480 - PEEK_VIEW_HEIGHT, PEEK_VIEW_WIDTH, PEEK_VIEW_HEIGHT)
        walk = StandbyMotion(panel, lake, shade, portrait, clock, null, listOf(gear, standbyNightBtn, deckBtn, brand))
    }

    private fun tickStandbyPeek() {
        if (!::standbyPeekView.isInitialized) return
        val st = EchoMuseRuntime.state.value
        val standbyVisible = standbyContainer.isShown && hasWindowFocus() &&
            settingsOverlay.visibility != View.VISIBLE &&
            deckOverlay.visibility != View.VISIBLE
        val allowed = StandbyPeekPlanner.canPeek(
            standbyVisible = standbyVisible,
            peekEnabled = st.peekEnabled,
            nightDimEnabled = st.nightDimEnabled,
            motionAnimating = walk.isAnimating,
        )
        if (!allowed) {
            if (standbyPeekView.isActive) {
                standbyPeekView.hideImmediately()
                setStandbyCircleAvatarHidden(hidden = false, animate = false)
            }
        }
    }

    private fun setStandbyCircleAvatarHidden(hidden: Boolean, animate: Boolean) {
        if (!::standbyAvatarVeil.isInitialized) return
        standbyAvatarVeil.animate().cancel()
        if (hidden) {
            standbyAvatarVeil.visibility = View.VISIBLE
            if (animate) {
                standbyAvatarVeil.animate().alpha(1f).setDuration(600L).start()
            } else {
                standbyAvatarVeil.alpha = 1f
            }
        } else {
            if (animate) {
                standbyAvatarVeil.visibility = View.VISIBLE
                standbyAvatarVeil.animate()
                    .alpha(0f)
                    .setDuration(750L)
                    .withEndAction { standbyAvatarVeil.visibility = View.GONE }
                    .start()
            } else {
                standbyAvatarVeil.alpha = 0f
                standbyAvatarVeil.visibility = View.GONE
            }
        }
    }

    private fun willPeekOnReturn(): Boolean {
        val st = EchoMuseRuntime.state.value
        return StandbyPeekPlanner.canPeek(
            standbyVisible = standbyContainer.isShown && hasWindowFocus(),
            peekEnabled = st.peekEnabled,
            nightDimEnabled = st.nightDimEnabled,
            motionAnimating = walk.isAnimating,
        )
    }

    private fun triggerStandbyPeek(force: Boolean, animateCircleFadeOut: Boolean = false) {
        if (!::standbyPeekView.isInitialized) return
        val st = EchoMuseRuntime.state.value
        val standbyVisible = standbyContainer.isShown && hasWindowFocus() &&
            settingsOverlay.visibility != View.VISIBLE &&
            deckOverlay.visibility != View.VISIBLE
        if (!force && !StandbyPeekPlanner.canPeek(
                standbyVisible = standbyVisible,
                peekEnabled = st.peekEnabled,
                nightDimEnabled = st.nightDimEnabled,
                motionAnimating = walk.isAnimating,
            )
        ) {
            setStandbyCircleAvatarHidden(hidden = false, animate = false)
            return
        }
        val edge = StandbyPeekPlanner.pickEdge(walk.isAvatarOnLeft)
        val lp = standbyPeekView.layoutParams as FrameLayout.LayoutParams
        lp.leftMargin = if (edge == PeekEdge.LEFT) 0 else 960 - PEEK_VIEW_WIDTH
        lp.topMargin = 480 - PEEK_VIEW_HEIGHT
        standbyPeekView.layoutParams = lp
        setStandbyCircleAvatarHidden(hidden = true, animate = animateCircleFadeOut)
        standbyPeekView.startPeek(edge) {
            setStandbyCircleAvatarHidden(hidden = false, animate = true)
        }
    }

    private fun buildCallLayout() = FrameLayout(this).apply {
        visibility = View.GONE
        setBackgroundColor(0xFF11172E.toInt())
        callName = label("", 24, true).apply {
            gravity = Gravity.CENTER_VERTICAL
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            icon(R.drawable.ic_wave, 34, mint)
        }
        place(callName, 484, 28, 236, 54)
        callMode = label("", 18).apply {
            setTextColor(0xFFB4C1DF.toInt())
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            maxLines = 1
        }
        place(callMode, 724, 28, 196, 54)
        val orb = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            gradientType = GradientDrawable.RADIAL_GRADIENT
            gradientRadius = 396f
            setGradientCenter(.65f, .28f)
            colors = intArrayOf(0xFFD3FFF7.toInt(), 0xFF47C9D6.toInt(), 0xFF6158C7.toInt(), 0xFFFFABAF.toInt())
        }
        val callBodyFrame = FrameLayout(context).apply {
            outlineProvider = roundedOutline(210f)
            clipToOutline = true
        }
        place(callBodyFrame, 30, 30, 420, 420)
        callLiveVideoView = TextureView(context).apply {
            visibility = View.GONE
            surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                    callLiveSurface?.release()
                    val surf = Surface(st)
                    callLiveSurface = surf
                    EchoMuseRuntime.attachVideoSurface(surf)
                    if (lastLiveVideoW > 0 && lastLiveVideoH > 0) {
                        applyAspectFitMatrix(callLiveVideoView, lastLiveVideoW, lastLiveVideoH)
                    }
                }

                override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {
                    if (lastLiveVideoW > 0 && lastLiveVideoH > 0) {
                        applyAspectFitMatrix(callLiveVideoView, lastLiveVideoW, lastLiveVideoH)
                    }
                }

                override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                    EchoMuseRuntime.attachVideoSurface(null)
                    callLiveSurface?.release()
                    callLiveSurface = null
                    return true
                }

                override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
            }
        }
        val videoBackdrop = View(context).apply { setBackgroundColor(Color.WHITE) }
        callBodyFrame.addView(videoBackdrop, MATCH_PARENT, MATCH_PARENT)
        callBodyFrame.place(callLiveVideoView, 35, 35, 350, 350)
        callLiveVideoCover = View(context).apply { setBackgroundColor(Color.WHITE) }
        callBodyFrame.addView(callLiveVideoCover, MATCH_PARENT, MATCH_PARENT)
        callAvatarImage = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(Color.WHITE)
        }
        callBodyFrame.place(callAvatarImage, 19, 38, 382, 382)
        callAvatarVideo = avatarVideo()
        callBodyFrame.place(callAvatarVideo, 19, 38, 382, 382)
        stageVisualizer = StageVisualizerView(context).apply { background = orb }
        callBodyFrame.addView(stageVisualizer, MATCH_PARENT, MATCH_PARENT)
        callHeaderText = label("", 23, true).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setTextColor(mint)
        }
        place(callHeaderText, 484, 88, 436, 58)
        captionScrollView = ScrollView(context).apply {
            setPadding(0, 6, 0, 6)
            isVerticalScrollBarEnabled = true
            setOnTouchListener { _, ev ->
                if (ev.action == MotionEvent.ACTION_MOVE || ev.action == MotionEvent.ACTION_DOWN) {
                    userScrolledUp = true
                    jumpLatestBtn.visibility = View.VISIBLE
                    scheduleAutoScrollResume()
                }
                false
            }
            captionTextView = TextView(context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
                setLineSpacing(dp(6).toFloat(), 1.15f)
                setTextColor(0xFFFFFFFF.toInt())
            }
            addView(captionTextView, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        place(captionScrollView, 484, 146, 436, 220)
        jumpLatestBtn = TextView(context).apply {
            text = getString(R.string.call_jump_latest)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(0xFF0B0E14.toInt())
            gravity = Gravity.CENTER
            maxLines = 1
            setPadding(dp(14), dp(8), dp(14), dp(8))
            background = roundedBg(0xFF38BDF8.toInt(), dp(20).toFloat())
            visibility = View.GONE
            setOnClickListener {
                userScrolledUp = false
                visibility = View.GONE
                captionScrollView.post { captionScrollView.fullScroll(View.FOCUS_DOWN) }
            }
        }
        place(jumpLatestBtn, 739, 308, 176, 54)
        bargeInBtn = label(getString(R.string.call_barge_in), 22, true).apply {
            setTextColor(ink)
            background = roundedBg(mint, 32f)
            setOnClickListener {
                if (EchoMuseRuntime.state.value.callPhase == CallPhase.SPEAKING) EchoMuseRuntime.bargeInCall()
            }
        }
        place(bargeInBtn, 484, 382, 190, 64)
        callTypeBtn = iconRoundButton(R.drawable.ic_keyboard, 28, 32f, getString(R.string.cd_type_message)) {
            showTextChatInputDialog()
        }
        place(callTypeBtn, 686, 382, 68, 64)
        val hangup = label(getString(R.string.call_hangup), 23, true).apply {
            background = roundedBg(0xFFFA686D.toInt(), 32f)
            setTextColor(0xFF240D14.toInt())
            icon(R.drawable.ic_phone, 26, 0xFF240D14.toInt())
            setPadding(30, 0, 30, 0)
            setOnClickListener { EchoMuseRuntime.hangupCall() }
        }
        place(hangup, 766, 382, 154, 64)
    }

    private fun buildSetupLayout() = FrameLayout(this).apply {
        visibility = View.GONE
        setupStepHeader = label("", 30, true).apply { gravity = Gravity.CENTER_VERTICAL }
        place(setupStepHeader, 40, 28, 750, 54)
        setupCloseBtn = roundButton(R.drawable.ic_close, getString(R.string.cd_back_to_standby)) { EchoMuseRuntime.openSetupStep(null) }
        place(setupCloseBtn, 866, 28, 54, 54)
        setupTitle = label("", 26, true)
        place(setupTitle, 40, 94, 880, 44)
        setupStatus = label("", 20).apply { setTextColor(mint) }
        place(setupStatus, 40, 140, 880, 74)
        setupHelpTitle = label("", 20, true)
        place(setupHelpTitle, 40, 218, 880, 36)
        setupHelp = label("", 19).apply {
            setTextColor(0xFFD4DAEF.toInt())
            setLineSpacing(6f, 1f)
        }
        place(setupHelp, 40, 256, 880, 108)
        val actions = LinearLayout(context).apply { gravity = Gravity.CENTER }
        setupSecondaryBtn = label("", 20, true).apply {
            background = roundedBg(0x12FFFFFF, 30f, 0x2BFFFFFF, 1)
            setPadding(26, 0, 26, 0)
        }
        actions.addView(setupSecondaryBtn, LinearLayout.LayoutParams(WRAP_CONTENT, 60).apply { marginEnd = 16 })
        setupPrimaryBtn = label("", 20, true).apply {
            setTextColor(ink)
            setPadding(30, 0, 30, 0)
        }
        actions.addView(setupPrimaryBtn, WRAP_CONTENT, 60)
        place(actions, 40, 380, 880, 60)
    }

    private fun buildSettingsOverlay() = FrameLayout(this).apply {
        val overlay = this
        setBackgroundColor(0xFF11172E.toInt())
        visibility = View.GONE
        isClickable = true
        place(label(getString(R.string.settings_title), 30, true).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
        }, 40, 28, 400, 54)
        place(roundButton(R.drawable.ic_close, getString(R.string.cd_close)) { closeSettingsOverlay() }, 866, 28, 54, 54)
        val list = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = true
            addView(list, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        place(scroll, 40, 82, 880, 386)
        var rowCount = 0
        fun row(title: String): LinearLayout {
            if (rowCount > 0) {
                list.addView(View(context).apply { setBackgroundColor(0x21FFFFFF) },
                    LinearLayout.LayoutParams(MATCH_PARENT, 1))
            }
            rowCount++
            val line = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
            line.addView(label(title, 22).apply { gravity = Gravity.CENTER_VERTICAL }, LinearLayout.LayoutParams(0, 62, 1f))
            list.addView(line, LinearLayout.LayoutParams(MATCH_PARENT, 64))
            return line
        }
        fun LinearLayout.option(name: String, action: () -> Unit): TextView {
            val button = label(name, 19, true).apply {
                setPadding(24, 0, 24, 0)
                background = roundedBg(0x12FFFFFF, 24f, 0x2BFFFFFF, 1)
                setOnClickListener { action() }
            }
            addView(button, LinearLayout.LayoutParams(WRAP_CONTENT, 48).apply { marginStart = 14 })
            return button
        }
        chatButton = row(getString(R.string.settings_row_chat)).option("") { showChatPicker() }.apply {
            maxWidth = 590
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val modes = row(getString(R.string.settings_row_call_mode))
        modeButtons = listOf(
            getString(R.string.settings_mode_voice),
            getString(R.string.settings_mode_video),
            getString(R.string.settings_mode_irodori),
        ).mapIndexed { index, name ->
            modes.option(name) {
                EchoMuseRuntime.setCallMode(video = index == 1, sttChat = index == 2)
            }
        }
        modes.option(getString(R.string.settings_action_tts)) {
            overlay.visibility = View.GONE
            showIrodoriTtsDialog()
        }
        val weather = row(getString(R.string.settings_row_weather))
        weatherLocationStatus = label("", 17).apply { setTextColor(0xFFB4C1DF.toInt()) }
        weather.addView(weatherLocationStatus)
        weather.option(getString(R.string.settings_action_change)) {
            overlay.visibility = View.GONE
            showWeatherLocationDialog()
        }
        val deck = row(getString(R.string.settings_row_deck))
        deckStatus = label("", 17).apply { setTextColor(0xFFB4C1DF.toInt()) }
        deck.addView(deckStatus)
        deck.option(getString(R.string.deck_settings)) {
            overlay.visibility = View.GONE
            showDeckConfigDialog()
        }
        wakeSwitch = android.widget.Switch(context).apply {
            contentDescription = getString(R.string.cd_wake_listening)
            thumbTintList = android.content.res.ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(mint, Color.LTGRAY))
            switchMinWidth = 70
            setOnClickListener { EchoMuseRuntime.setWakeWordEnabled(isChecked) }
        }
        row(getString(R.string.settings_row_wake)).addView(wakeSwitch, 80, 60)
        val peekRow = row(getString(R.string.settings_row_peek))
        peekSwitch = android.widget.Switch(context).apply {
            contentDescription = getString(R.string.settings_row_peek)
            thumbTintList = android.content.res.ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(mint, Color.LTGRAY))
            switchMinWidth = 70
            setOnClickListener { EchoMuseRuntime.setPeekEnabled(isChecked) }
        }
        peekRow.addView(peekSwitch, 80, 60)
        peekRow.option(getString(R.string.settings_peek_test)) {
            setStandbyCircleAvatarHidden(hidden = true, animate = false)
            overlay.visibility = View.GONE
            standbyPeekView.post { triggerStandbyPeek(force = true, animateCircleFadeOut = false) }
        }
        val sensitivity = row(getString(R.string.settings_row_sensitivity))
        sensitivityButtons = mapOf(
            WakeSensitivity.LOW to getString(R.string.settings_sensitivity_low),
            WakeSensitivity.DEFAULT to getString(R.string.settings_sensitivity_default),
            WakeSensitivity.HIGH to getString(R.string.settings_sensitivity_high),
        ).mapValues { (level, name) ->
            sensitivity.option(name) { EchoMuseRuntime.setWakeSensitivity(level) }
        }
        val pairing = row(getString(R.string.settings_row_pairing))
        pairStatus = label("", 17).apply { setTextColor(0xFFB4C1DF.toInt()) }
        pairing.addView(pairStatus)
        pairing.option(getString(R.string.settings_action_repair)) {
            overlay.visibility = View.GONE
            EchoMuseRuntime.openSetupStep(2)
        }
        val token = row(getString(R.string.settings_row_token))
        tokenStatus = label("", 17).apply { setTextColor(0xFFB4C1DF.toInt()) }
        token.addView(tokenStatus)
        token.option(getString(R.string.settings_action_change)) {
            overlay.visibility = View.GONE
            showTokenInputDialog()
        }
    }

    private fun buildDeckOverlay() = object : FrameLayout(this) {
        override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
            if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                deckLastTouchMs = SystemClock.uptimeMillis()
            }
            return super.dispatchTouchEvent(ev)
        }
    }.apply {
        setBackgroundColor(0xFF08090B.toInt())
        visibility = View.GONE
        isClickable = true

        deckContentLayer = FrameLayout(context)
        addView(deckContentLayer, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        // 5x3 flat matte icon-only Stream Deck grid (132x132, centered on 960x480)
        val cols = 5
        val rows = 3
        val keySize = 132
        val gap = 18
        val startX = 114
        val startY = 24
        val actions = DeckAction.entries

        for (idx in 0 until cols * rows) {
            val col = idx % cols
            val row = idx / cols
            val x = startX + col * (keySize + gap)
            val y = startY + row * (keySize + gap)
            val action = actions.getOrNull(idx)

            val keyView = if (action != null) {
                StreamDeckKeyView(
                    context = context,
                    iconDrawable = getDrawable(action.iconRes),
                    description = getString(action.labelRes),
                    tintWhite = action.tintWhite,
                ).apply {
                    setOnClickListener {
                        if (!EchoMuseRuntime.getDeckConfig().isConfigured) {
                            deckStatusText.text = getString(R.string.deck_error_not_configured)
                            deckStatusText.setTextColor(0xFFFF949A.toInt())
                            return@setOnClickListener
                        }
                        deckStatusText.text = ""
                        uiScope.launch {
                            when (val res = EchoMuseRuntime.triggerDeckAction(action.id)) {
                                is DeckResult.Ok -> flashSuccess()
                                is DeckResult.Unauthorized -> {
                                    deckStatusText.text = getString(R.string.dialog_deck_test_401)
                                    deckStatusText.setTextColor(0xFFFF949A.toInt())
                                }
                                is DeckResult.Error -> {
                                    deckStatusText.text = res.message
                                    deckStatusText.setTextColor(0xFFFF949A.toInt())
                                }
                            }
                        }
                    }
                }
            } else {
                StreamDeckKeyView(context = context, iconDrawable = null)
            }
            deckContentLayer.place(keyView, x, y, keySize, keySize)
        }

        // Minimal corner close button only
        deckContentLayer.place(FrameLayout(context).apply {
            background = roundedBg(0xFF1A1B1F.toInt(), 20f, 0xFF2A2C33.toInt(), 1)
            contentDescription = getString(R.string.cd_close)
            isClickable = true
            isFocusable = true
            addView(ImageView(context).apply {
                setImageResource(R.drawable.ic_close)
                setColorFilter(0xFF9CA3AF.toInt())
                scaleType = ImageView.ScaleType.FIT_CENTER
            }, FrameLayout.LayoutParams(18, 18, Gravity.CENTER))
            setOnClickListener { closeDeckOverlay() }
        }, 904, 16, 40, 40)

        deckStatusText = label("", 14).apply {
            setTextColor(0xFFFF949A.toInt())
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        deckContentLayer.place(deckStatusText, 114, 452, 732, 22)
    }

    private fun openDeckOverlay() {
        walk.stop()
        deckStatusText.text = ""
        val now = SystemClock.uptimeMillis()
        deckLastTouchMs = now
        deckNextShiftMs = now + DECK_SHIFT_INTERVAL_MS
        deckShiftIndex = 0
        deckContentLayer.animate().cancel()
        deckContentLayer.translationX = 0f
        deckContentLayer.translationY = 0f
        deckOverlay.visibility = View.VISIBLE
    }

    private fun closeSettingsOverlay(triggerPeek: Boolean = true) {
        val shouldPeek = triggerPeek && ::standbyPeekView.isInitialized && willPeekOnReturn()
        if (shouldPeek) {
            setStandbyCircleAvatarHidden(hidden = true, animate = false)
        }
        if (::settingsOverlay.isInitialized) {
            settingsOverlay.visibility = View.GONE
        }
        if (shouldPeek) {
            standbyPeekView.post { triggerStandbyPeek(force = false, animateCircleFadeOut = false) }
        }
    }

    private fun closeDeckOverlay(triggerPeek: Boolean = true) {
        val shouldPeek = triggerPeek && ::standbyPeekView.isInitialized && willPeekOnReturn()
        if (shouldPeek) {
            setStandbyCircleAvatarHidden(hidden = true, animate = false)
        }
        deckContentLayer.animate().cancel()
        deckContentLayer.translationX = 0f
        deckContentLayer.translationY = 0f
        deckOverlay.visibility = View.GONE
        if (shouldPeek) {
            standbyPeekView.post { triggerStandbyPeek(force = false, animateCircleFadeOut = false) }
        }
    }

    private fun tickDeckProtection() {
        if (!::deckOverlay.isInitialized || deckOverlay.visibility != View.VISIBLE) return
        if (!hasWindowFocus()) return
        val now = SystemClock.uptimeMillis()
        if (deckLastTouchMs == 0L) {
            deckLastTouchMs = now
            deckNextShiftMs = now + DECK_SHIFT_INTERVAL_MS
            return
        }
        if (now - deckLastTouchMs >= DECK_IDLE_TIMEOUT_MS) {
            closeDeckOverlay()
            return
        }
        if (now >= deckNextShiftMs) {
            val (x, y) = DECK_SHIFTS[deckShiftIndex]
            deckShiftIndex = (deckShiftIndex + 1) % DECK_SHIFTS.size
            deckContentLayer.animate().translationX(x).translationY(y).setDuration(2000L).start()
            deckNextShiftMs = now + DECK_SHIFT_INTERVAL_MS
        }
    }

    private fun showDeckConfigDialog() {
        val current = EchoMuseRuntime.getDeckConfig()
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(10), dp(18), dp(6))
        }
        val urlInput = EditText(this).apply {
            hint = getString(R.string.dialog_deck_url_hint)
            setText(current.baseUrl)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setSingleLine(true)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        }
        val tokenInput = EditText(this).apply {
            hint = if (current.apiKey.isNotBlank()) {
                "${getString(R.string.dialog_deck_token_hint)} (${current.maskedApiKey()})"
            } else {
                getString(R.string.dialog_deck_token_hint)
            }
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setSingleLine(true)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        }
        val statusText = label("", 14).apply {
            setTextColor(0xFF94A3B8.toInt())
            setPadding(0, dp(6), 0, 0)
        }
        container.addView(urlInput)
        container.addView(tokenInput)
        container.addView(statusText)

        val dialog = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(getString(R.string.dialog_deck_title))
            .setView(container)
            .setPositiveButton(getString(R.string.dialog_save), null)
            .setNeutralButton(getString(R.string.dialog_deck_test), null)
            .setNegativeButton(getString(R.string.dialog_cancel), null)
            .show()

        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val newKey = tokenInput.text.toString().trim()
            val res = EchoMuseRuntime.saveDeckConfig(
                baseUrl = urlInput.text.toString(),
                apiKey = if (newKey.isNotEmpty()) newKey else null,
            )
            if (res.isSuccess) {
                Toast.makeText(this, getString(R.string.dialog_deck_saved), Toast.LENGTH_SHORT).show()
                deckStatusText.text = ""
                dialog.dismiss()
            } else {
                statusText.text = res.exceptionOrNull()?.message ?: "Invalid URL"
                statusText.setTextColor(0xFFFF949A.toInt())
            }
        }
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            statusText.text = getString(R.string.dialog_deck_testing)
            statusText.setTextColor(0xFF94A3B8.toInt())
            val newKey = tokenInput.text.toString().trim()
            val draft = try {
                DeckConfig(
                    baseUrl = DeckConfig.normalizeUrl(urlInput.text.toString()),
                    apiKey = if (newKey.isNotEmpty()) newKey else current.apiKey,
                )
            } catch (e: Exception) {
                statusText.text = e.message ?: "Invalid URL"
                statusText.setTextColor(0xFFFF949A.toInt())
                return@setOnClickListener
            }
            uiScope.launch {
                when (val r = EchoMuseRuntime.testDeckConnection(draft)) {
                    is DeckResult.Ok -> {
                        statusText.text = getString(R.string.dialog_deck_test_ok)
                        statusText.setTextColor(0xFF34D399.toInt())
                    }
                    is DeckResult.Unauthorized -> {
                        statusText.text = getString(R.string.dialog_deck_test_401)
                        statusText.setTextColor(0xFFFF949A.toInt())
                    }
                    is DeckResult.Error -> {
                        statusText.text = r.message
                        statusText.setTextColor(0xFFFF949A.toInt())
                    }
                }
            }
        }
    }

    private fun AlertDialog.Builder.showChatDialog() {
        chatDialog = show().apply {
            getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(mint)
            getButton(AlertDialog.BUTTON_NEGATIVE).setTextColor(Color.WHITE)
            getButton(AlertDialog.BUTTON_NEUTRAL).setTextColor(mint)
            setOnDismissListener { if (chatDialog === it) chatDialog = null }
        }
    }

    private fun showChatPicker() {
        val state = EchoMuseRuntime.state.value
        val chats = state.chats ?: return
        val keys = listOf(ChatTargets.MAIN) + chats.threads.keys
        val labels = (listOf(getString(R.string.chat_main)) + chats.threads.keys).toTypedArray()
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(getString(R.string.dialog_chat_picker_title))
            .setSingleChoiceItems(labels, keys.indexOf(chats.selected)) { dialog, index ->
                dialog.dismiss()
                applyChat(state.pairedOwnerKey, keys[index])
            }
            .setNeutralButton(getString(R.string.dialog_chat_new_button)) { _, _ -> showNewChat(state.pairedOwnerKey) }
            .setNegativeButton(getString(R.string.dialog_cancel), null)
            .showChatDialog()
    }

    private fun showNewChat(owner: String) {
        val input = EditText(this).apply {
            hint = getString(R.string.dialog_new_chat_hint)
            setSingleLine()
        }
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(getString(R.string.dialog_new_chat_title))
            .setMessage(getString(R.string.dialog_new_chat_message, getString(R.string.chat_first_message)))
            .setView(FrameLayout(this).apply {
                setPadding(24, 8, 24, 0)
                addView(input, MATCH_PARENT, WRAP_CONTENT)
            })
            .setPositiveButton(getString(R.string.dialog_new_chat_confirm)) { _, _ -> applyChat(owner, input.text.toString(), ChatAction.CREATE_AND_SELECT) }
            .setNegativeButton(getString(R.string.dialog_cancel), null)
            .showChatDialog()
    }

    private fun applyChat(owner: String, name: String, action: ChatAction = ChatAction.SELECT) {
        uiScope.launch {
            try {
                EchoMuseRuntime.changeChat(owner, name, action)
            } catch (e: CommandFailure) {
                Toast.makeText(this@MainActivity, e.message, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun showTokenInputDialog() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(10), dp(18), dp(6))
        }
        val counterText = TextView(this).apply {
            text = getString(R.string.dialog_token_counter_initial)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(0xFF94A3B8.toInt())
        }
        val input = EditText(this).apply {
            hint = "mgst_..."
            setText("mgst_")
            setSelection(text.length)
            typeface = Typeface.MONOSPACE
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_ACTION_DONE
            setSingleLine(true)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    val str = s?.toString()?.trim() ?: ""
                    val ok = GadgetStateStore.isValidSdkToken(str)
                    counterText.text = getString(
                        if (ok) R.string.dialog_token_counter_valid else R.string.dialog_token_counter_progress,
                        str.length,
                    )
                    counterText.setTextColor(if (ok) 0xFF34D399.toInt() else 0xFF94A3B8.toInt())
                }
            })
        }
        container.addView(counterText)
        container.addView(input)

        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(getString(R.string.dialog_token_title))
            .setView(container)
            .setPositiveButton(getString(R.string.dialog_save)) { _, _ ->
                val res = EchoMuseRuntime.setSdkToken(input.text.toString())
                if (res.isFailure) {
                    val errMsg = when (val ex = res.exceptionOrNull()) {
                        is IllegalArgumentException, null -> getString(R.string.dialog_token_error_fallback)
                        else -> ex.message ?: getString(R.string.dialog_token_error_fallback)
                    }
                    AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                        .setTitle(getString(R.string.dialog_token_error_title))
                        .setMessage(errMsg)
                        .setPositiveButton(getString(R.string.dialog_retry_input)) { _, _ -> showTokenInputDialog() }
                        .setNegativeButton(getString(R.string.dialog_cancel), null)
                        .show()
                }
            }
            .setNegativeButton(getString(R.string.dialog_cancel), null)
            .show()
    }

    private fun iconRoundButton(iconRes: Int, iconSizePx: Int, radiusPx: Float, description: String, action: () -> Unit) =
        FrameLayout(this).apply {
            background = roundedBg(0x18FFFFFF, radiusPx, 0x38FFFFFF, 1)
            contentDescription = description
            isClickable = true
            isFocusable = true
            addView(
                ImageView(context).apply {
                    setImageResource(iconRes)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                },
                FrameLayout.LayoutParams(iconSizePx, iconSizePx, Gravity.CENTER),
            )
            setOnClickListener { action() }
        }

    private fun showTextChatInputDialog() {
        val container = FrameLayout(this).apply {
            setPadding(dp(16), dp(8), dp(16), dp(2))
        }
        var dialog: AlertDialog? = null
        val input = EditText(this).apply {
            hint = getString(R.string.dialog_type_hint)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_ACTION_SEND
            setSingleLine(true)
        }
        fun submit() {
            val text = input.text.toString().trim()
            if (text.isEmpty()) return
            val ok = EchoMuseRuntime.sendTextChatMessage(text)
            if (ok) {
                dialog?.dismiss()
            } else {
                Toast.makeText(
                    this@MainActivity,
                    getString(R.string.error_text_chat_disconnected),
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
        input.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND || actionId == EditorInfo.IME_ACTION_DONE) {
                submit()
                true
            } else {
                false
            }
        }
        input.setOnKeyListener { _, keyCode, event ->
            if (keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN && !event.isShiftPressed) {
                submit()
                true
            } else {
                false
            }
        }
        container.addView(input, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        dialog = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setView(container)
            .setPositiveButton(getString(R.string.dialog_send), null)
            .setNegativeButton(getString(R.string.dialog_cancel), null)
            .create()
        dialog.setOnDismissListener { EchoMuseRuntime.setCallTypingActive(false) }
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        EchoMuseRuntime.setCallTypingActive(true)
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(mint)
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setTextColor(Color.WHITE)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { submit() }
        input.requestFocus()
    }

    private fun showWeatherLocationDialog() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(12), dp(18), dp(4))
        }
        val input = EditText(this).apply {
            hint = getString(R.string.dialog_weather_hint)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_ACTION_SEARCH
            setSingleLine(true)
        }
        val status = label("", 14).apply {
            setTextColor(0xFF94A3B8.toInt())
            gravity = Gravity.START
            setPadding(0, dp(6), 0, 0)
        }
        container.addView(input, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        container.addView(status, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        val dialog = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(getString(R.string.dialog_weather_title))
            .setView(container)
            .setPositiveButton(getString(R.string.dialog_weather_search), null)
            .setNegativeButton(getString(R.string.dialog_cancel), null)
            .create()

        fun doSearch() {
            val query = input.text.toString().trim()
            if (query.isEmpty()) return
            status.text = getString(R.string.weather_loading)
            status.setTextColor(0xFF94A3B8.toInt())
            uiScope.launch {
                val results = try {
                    EchoMuseRuntime.searchWeatherLocations(query)
                } catch (_: Exception) {
                    status.text = getString(R.string.dialog_weather_error)
                    status.setTextColor(0xFFFF949A.toInt())
                    return@launch
                }
                if (results.isEmpty()) {
                    status.text = getString(R.string.dialog_weather_not_found)
                    status.setTextColor(0xFFFF949A.toInt())
                    return@launch
                }
                dialog.dismiss()
                if (results.size == 1) {
                    EchoMuseRuntime.setWeatherLocation(results[0])
                } else {
                    val labels = results.map { it.name }.toTypedArray()
                    AlertDialog.Builder(this@MainActivity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                        .setTitle(getString(R.string.dialog_weather_title))
                        .setItems(labels) { d, idx ->
                            d.dismiss()
                            EchoMuseRuntime.setWeatherLocation(results[idx])
                        }
                        .setNegativeButton(getString(R.string.dialog_cancel), null)
                        .show()
                }
            }
        }

        input.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                doSearch()
                true
            } else {
                false
            }
        }
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(mint)
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setTextColor(Color.WHITE)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { doSearch() }
    }

    private fun weatherIconRes(kind: WeatherKind, isDay: Boolean): Int = when (kind) {
        WeatherKind.CLEAR -> if (isDay) R.drawable.ic_weather_clear else R.drawable.ic_weather_clear_night
        WeatherKind.PARTLY_CLOUDY -> if (isDay) R.drawable.ic_weather_partly_cloudy else R.drawable.ic_weather_partly_cloudy_night
        WeatherKind.CLOUDY -> R.drawable.ic_weather_cloudy
        WeatherKind.RAIN -> R.drawable.ic_weather_rain
        WeatherKind.SNOW -> R.drawable.ic_weather_snow
        WeatherKind.THUNDER -> R.drawable.ic_weather_thunder
    }

    private fun renderWeather(st: EchoMuseUiState) {
        val w = st.weather
        weatherCityText.text = w?.locationName ?: st.weatherLocationName
        if (w == null) {
            weatherNowIcon.setImageResource(R.drawable.ic_weather_cloudy)
            weatherNowIcon.alpha = 0.45f
            weatherNowTemp.text = "--°"
            weatherNowDetail.text = getString(R.string.weather_loading)
            weatherSlotViews.forEach { slot ->
                slot.time.text = "--"
                slot.icon.setImageResource(R.drawable.ic_weather_cloudy)
                slot.icon.alpha = 0.45f
                slot.temp.text = "--°"
                slot.precip.text = "--%"
            }
            return
        }
        weatherNowIcon.setImageResource(weatherIconRes(w.kind, w.isDay))
        weatherNowIcon.alpha = 1f
        weatherNowTemp.text = "${w.currentTempC}°"
        weatherNowDetail.text = getString(R.string.weather_hi_lo, w.highTempC, w.lowTempC) + "\n" +
            getString(R.string.weather_precip, w.precipProb)
        weatherSlotViews.forEachIndexed { idx, views ->
            val item = w.slots.getOrNull(idx)
            if (item == null) {
                views.time.text = "--"
                views.icon.setImageResource(R.drawable.ic_weather_cloudy)
                views.icon.alpha = 0.45f
                views.temp.text = "--°"
                views.precip.text = "--%"
            } else {
                views.time.text = getString(R.string.weather_hour_fmt, item.hour)
                views.icon.setImageResource(weatherIconRes(item.kind, item.isDay))
                views.icon.alpha = 1f
                views.temp.text = "${item.tempC}°"
                views.precip.text = "${item.precipProb}%"
            }
        }
    }

    private fun showIrodoriTtsDialog() {
        val current = EchoMuseRuntime.getIrodoriTtsConfig()
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(10), dp(18), dp(6))
        }
        val baseUrlInput = EditText(this).apply {
            hint = getString(R.string.dialog_tts_base_url_hint)
            setText(current.baseUrl)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setSingleLine(true)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        }
        val gistUrlInput = EditText(this).apply {
            hint = getString(R.string.dialog_tts_gist_url_hint)
            setText(current.gistRawUrl)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setSingleLine(true)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        }
        val apiKeyInput = EditText(this).apply {
            hint = if (current.apiKey.isNotBlank()) {
                "${getString(R.string.dialog_tts_api_key_hint)} (${current.maskedApiKey()})"
            } else {
                getString(R.string.dialog_tts_api_key_hint)
            }
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setSingleLine(true)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        }
        var selectedFormat = current.format
        val formatRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, dp(4))
        }
        formatRow.addView(label(getString(R.string.dialog_tts_format_label), 15).apply {
            setPadding(0, 0, dp(12), 0)
        })
        val fmtButtons = mutableListOf<TextView>()
        fun styleFmtButton(btn: TextView, selected: Boolean) {
            btn.background = roundedBg(if (selected) mint else 0x12FFFFFF, 24f, if (selected) mint else 0x2BFFFFFF, 1)
            btn.setTextColor(if (selected) ink else Color.WHITE)
        }
        listOf(IrodoriTtsConfig.FORMAT_PCM to "PCM 24kHz", IrodoriTtsConfig.FORMAT_MP3 to "MP3").forEach { (fmt, title) ->
            val btn = label(title, 15, true).apply {
                setPadding(dp(14), dp(6), dp(14), dp(6))
                styleFmtButton(this, selectedFormat == fmt)
                setOnClickListener {
                    selectedFormat = fmt
                    fmtButtons.forEachIndexed { idx, b ->
                        styleFmtButton(b, (if (idx == 0) IrodoriTtsConfig.FORMAT_PCM else IrodoriTtsConfig.FORMAT_MP3) == selectedFormat)
                    }
                }
            }
            fmtButtons.add(btn)
            formatRow.addView(btn, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(8) })
        }
        val statusText = label("", 14).apply {
            setTextColor(0xFF94A3B8.toInt())
            setPadding(0, dp(6), 0, 0)
        }
        container.addView(baseUrlInput)
        container.addView(gistUrlInput)
        container.addView(apiKeyInput)
        container.addView(formatRow)
        container.addView(statusText)

        val dialog = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(getString(R.string.dialog_tts_title))
            .setView(container)
            .setPositiveButton(getString(R.string.dialog_save), null)
            .setNeutralButton(getString(R.string.dialog_tts_test), null)
            .setNegativeButton(getString(R.string.dialog_cancel), null)
            .show()

        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val newKey = apiKeyInput.text.toString().trim()
            val res = EchoMuseRuntime.saveIrodoriTtsConfig(
                baseUrl = baseUrlInput.text.toString(),
                gistRawUrl = gistUrlInput.text.toString(),
                apiKey = if (newKey.isNotEmpty()) newKey else null,
                format = selectedFormat,
            )
            if (res.isSuccess) {
                Toast.makeText(this, getString(R.string.dialog_tts_saved), Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            } else {
                statusText.text = res.exceptionOrNull()?.message ?: getString(R.string.dialog_tts_invalid_url)
                statusText.setTextColor(0xFFFF949A.toInt())
            }
        }
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            statusText.text = getString(R.string.dialog_tts_testing)
            statusText.setTextColor(0xFF94A3B8.toInt())
            val newKey = apiKeyInput.text.toString().trim()
            val draft = try {
                IrodoriTtsConfig(
                    baseUrl = IrodoriTtsConfig.normalizeHttpsUrl(baseUrlInput.text.toString()),
                    gistRawUrl = IrodoriTtsConfig.normalizeHttpsUrl(gistUrlInput.text.toString()),
                    apiKey = if (newKey.isNotEmpty()) newKey else current.apiKey,
                    format = selectedFormat,
                )
            } catch (e: Exception) {
                statusText.text = e.message ?: getString(R.string.dialog_tts_invalid_url)
                statusText.setTextColor(0xFFFF949A.toInt())
                return@setOnClickListener
            }
            uiScope.launch {
                val r = EchoMuseRuntime.testIrodoriTtsConnection(draft)
                when (r) {
                    is IrodoriHealthResult.Ok -> {
                        statusText.text = getString(R.string.dialog_tts_test_ok)
                        statusText.setTextColor(0xFF34D399.toInt())
                    }
                    is IrodoriHealthResult.Unauthorized -> {
                        statusText.text = getString(R.string.dialog_tts_test_401)
                        statusText.setTextColor(0xFFFF949A.toInt())
                    }
                    is IrodoriHealthResult.Error -> {
                        statusText.text = "Error (${r.code}): ${r.message}"
                        statusText.setTextColor(0xFFFF949A.toInt())
                    }
                }
            }
        }
    }

    private fun updateClockText() {
        if (!::clockTextView.isInitialized) return
        val now = LocalDateTime.now()
        val timeText = TIME_FMT.format(now)
        val dateText = DateTimeFormatter.ofPattern(getString(R.string.standby_date_pattern), Locale.getDefault()).format(now)
        if (clockTextView.text.toString() != timeText) {
            clockTextView.text = timeText
        }
        if (dateTextView.text.toString() != dateText) {
            dateTextView.text = dateText
        }
        updateStandbyBackground(
            EchoMuseRuntime.state.value.weather?.kind,
            animate = currentStandbyScene != null,
        )
    }

    private fun updateStandbyBackground(weatherKind: WeatherKind?, animate: Boolean) {
        if (!::standbyBgBase.isInitialized) return
        val scene = StandbyBackgroundResolver.resolve(LocalDateTime.now().hour, weatherKind)
        if (scene == currentStandbyScene) return
        standbyBgFade.animate().cancel()
        if (currentStandbyScene == null || !animate) {
            standbyBgBase.setImageResource(scene.drawableRes)
            standbyBgFade.alpha = 0f
        } else {
            standbyBgFade.setImageResource(scene.drawableRes)
            standbyBgFade.alpha = 0f
            standbyBgFade.animate()
                .alpha(1f)
                .setDuration(600L)
                .withEndAction {
                    standbyBgBase.setImageResource(scene.drawableRes)
                    standbyBgFade.alpha = 0f
                }
                .start()
        }
        currentStandbyScene = scene
    }

    private fun scheduleAutoScrollResume() {
        lastAutoScrollResetJob?.cancel()
        lastAutoScrollResetJob = uiScope.launch {
            delay(4000L)
            userScrolledUp = false
            jumpLatestBtn.visibility = View.GONE
            captionScrollView.post { captionScrollView.fullScroll(View.FOCUS_DOWN) }
        }
    }

    private var lastAppliedBrightness: Float? = null
    private var lastRenderedStage: ScreenStage? = null

    private fun renderState(st: EchoMuseUiState) {
        val stage = st.effectiveStage
        if (stage != ScreenStage.STANDBY || !st.isPaired) chatDialog?.dismiss()
        if (stage != lastRenderedStage) {
            lastRenderedStage = stage
            applyImmersiveFullscreen()
            if (stage == ScreenStage.CALL) {
                settingsOverlay.visibility = View.GONE
                if (::deckOverlay.isInitialized && deckOverlay.visibility == View.VISIBLE) {
                    closeDeckOverlay(triggerPeek = false)
                }
                userScrolledUp = false
                jumpLatestBtn.visibility = View.GONE
                lastLiveVideoW = 0
                lastLiveVideoH = 0
            }
        }
        val dimStyle = NightDimBrightness.compute(
            nightActive = st.nightDimEnabled,
            nightPercent = st.nightDimPercent,
            inCall = stage == ScreenStage.CALL,
        )
        if (dimStyle.scrimAlpha > 0) {
            dimScrimView.setBackgroundColor(Color.argb(dimStyle.scrimAlpha, 0, 0, 0))
            dimScrimView.visibility = View.VISIBLE
        } else {
            dimScrimView.visibility = View.GONE
        }
        if (lastAppliedBrightness != dimStyle.screenBrightness) {
            lastAppliedBrightness = dimStyle.screenBrightness
            val lp = window.attributes
            lp.screenBrightness = if (dimStyle.screenBrightness >= 0f) {
                dimStyle.screenBrightness
            } else {
                WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            }
            window.attributes = lp
        }
        val applyLowBrightness = st.nightDimEnabled && stage != ScreenStage.CALL

        val sig = when {
            st.callPhase == CallPhase.CONNECTING || st.callPhase == CallPhase.WAKING_VM ->
                PerimeterFrameView.SignalMode.CONNECTING
            st.callPhase == CallPhase.LISTENING -> PerimeterFrameView.SignalMode.LISTENING
            st.callPhase == CallPhase.THINKING -> PerimeterFrameView.SignalMode.THINKING
            st.callPhase == CallPhase.SPEAKING -> PerimeterFrameView.SignalMode.SPEAKING
            st.errorSeverity == ErrorSeverity.AUTH_REQUIRED -> PerimeterFrameView.SignalMode.ERROR
            st.errorSeverity == ErrorSeverity.NETWORK_WARNING -> PerimeterFrameView.SignalMode.WARNING
            else -> PerimeterFrameView.SignalMode.OFF
        }
        perimeterView.setSignal(sig, applyLowBrightness)
        perimeterView.setCountdown(if (sig == PerimeterFrameView.SignalMode.LISTENING) st.hangupSeconds else 0)

        val showSuspended = stage == ScreenStage.STANDBY && st.suspendedVmId != null
        suspendedPanel.visibility = if (showSuspended) View.VISIBLE else View.GONE
        standbyContainer.visibility = if (stage == ScreenStage.STANDBY && !showSuspended) View.VISIBLE else View.GONE
        callContainer.visibility = if (stage == ScreenStage.CALL) View.VISIBLE else View.GONE
        setupContainer.visibility = if (stage == ScreenStage.SETUP) View.VISIBLE else View.GONE

        if (stage != ScreenStage.STANDBY || showSuspended) walk.stop()
        // Live H.264 and avatar clips share the hardware decoder, so release the clip first.
        if (stage == ScreenStage.SETUP || (stage == ScreenStage.CALL && st.videoCallEnabled)) releaseClip()
        ensureStillBitmapLoaded(st.avatarAssets)

        when (stage) {
            ScreenStage.STANDBY -> if (!showSuspended) renderStandby(st) else releaseClip()
            ScreenStage.CALL -> renderCall(st)
            ScreenStage.SETUP -> renderSetup(st)
        }
        if (settingsOverlay.visibility == View.VISIBLE) renderSettings(st)
    }

    private fun renderStandby(st: EchoMuseUiState) {
        val label = when (val selected = st.chats?.selected) {
            ChatTargets.MAIN -> getString(R.string.app_name)
            null -> getString(R.string.standby_chat_load_error)
            else -> selected
        }
        if (chatLabel.text != label) chatLabel.text = label
        val muted = st.hardwareMicMuted
        val blocked = muted && st.errorSeverity == ErrorSeverity.NONE
        standbyPrimaryCard.isEnabled = !blocked
        micState.isEnabled = !blocked
        if (micState.tag != muted) {
            micState.tag = muted
            micState.text = if (muted) getString(R.string.standby_mic_off) else ""
            micState.contentDescription = if (muted) getString(R.string.cd_mic_off) else getString(R.string.cd_mic_on)
            micState.setTextColor(0xFFFF949A.toInt())
            micState.icon(if (muted) R.drawable.ic_muted else R.drawable.ic_mic, 25,
                if (muted) 0xFFFF949A.toInt() else mint)
        }
        if (standbyNightBtn.tag != st.nightDimMode) {
            standbyNightBtn.tag = st.nightDimMode
            val (iconRes, cdRes) = when (st.nightDimMode) {
                NightDimMode.AUTO -> R.drawable.ic_moon_auto to R.string.cd_auto_dim
                NightDimMode.NIGHT -> R.drawable.ic_moon to R.string.cd_night_mode
                NightDimMode.DAY -> R.drawable.ic_sun to R.string.cd_normal_brightness
            }
            standbyNightBtn.icon(iconRes, 26)
            standbyNightBtn.contentDescription = getString(cdRes)
        }
        pinnedNoticeView.text = st.pinnedNotice.ifEmpty { if (!st.linkConnected) st.linkStatusText else "" }
        renderWeather(st)
        updateStandbyBackground(st.weather?.kind, animate = currentStandbyScene != null)
        val hasAvatar = st.errorSeverity == ErrorSeverity.NONE && st.avatarAssets.hasAnyMedia
        standbyPrimaryTitle.visibility = if (hasAvatar) View.GONE else View.VISIBLE
        if (hasAvatar) {
            if (loadedStillBitmap != null) {
                standbyAvatarImage.setImageBitmap(loadedStillBitmap)
                standbyAvatarImage.visibility = View.VISIBLE
            } else {
                standbyAvatarImage.visibility = View.GONE
            }
            showClip(standbyAvatarVideo, st.avatarAssets.idleClip, st.avatarAssets)
            standbyPrimaryCard.setOnClickListener {
                EchoMuseRuntime.startVoiceCall()
            }
            standbyPrimaryCard.setOnLongClickListener(null)
        } else {
            releaseClip()
            standbyAvatarVideo.visibility = View.GONE
            standbyAvatarImage.visibility = View.GONE
            standbyPrimaryTitle.text = st.errorMessage.ifEmpty { st.museName } +
                if (st.errorSeverity == ErrorSeverity.NETWORK_WARNING) getString(R.string.standby_long_press_wifi) else ""
            standbyPrimaryCard.setOnClickListener {
                when (st.errorSeverity) {
                    ErrorSeverity.AUTH_REQUIRED -> EchoMuseRuntime.openSetupStep(2)
                    ErrorSeverity.NETWORK_WARNING -> EchoMuseRuntime.reconnectNow()
                    else -> EchoMuseRuntime.startVoiceCall()
                }
            }
            standbyPrimaryCard.setOnLongClickListener(null)
            if (st.errorSeverity == ErrorSeverity.NETWORK_WARNING) {
                standbyPrimaryCard.setOnLongClickListener {
                    startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
                    true
                }
            }
        }
    }

    private fun renderCall(st: EchoMuseUiState) {
        callName.text = st.museName
        callMode.text = when {
            st.sttChatModeEnabled -> getString(R.string.call_mode_irodori)
            !st.videoCallEnabled -> getString(R.string.call_mode_voice)
            st.liveVideoActive -> getString(R.string.call_mode_video_live)
            else -> getString(R.string.call_mode_video)
        }
        val countdown = st.callPhase == CallPhase.LISTENING && st.hangupSeconds > 0
        callHeaderText.setTextColor(if (countdown) 0xFFFFD38A.toInt() else mint)
        callHeaderText.text = when (st.callPhase) {
            CallPhase.CONNECTING -> getString(R.string.call_phase_connecting)
            CallPhase.WAKING_VM -> getString(R.string.call_phase_waking)
            CallPhase.LISTENING -> when {
                st.textChatActive -> ""
                countdown -> getString(R.string.call_phase_countdown, st.hangupSeconds)
                else -> getString(R.string.call_phase_listening)
            }
            CallPhase.THINKING -> getString(R.string.call_phase_thinking)
            CallPhase.SPEAKING -> getString(R.string.call_phase_speaking, st.museName)
            CallPhase.IDLE -> ""
        }
        // TextureView only creates its surface while VISIBLE, so a cover hides it until live video starts.
        val live = st.videoCallEnabled && st.liveVideoActive
        callLiveVideoView.visibility = if (st.videoCallEnabled) View.VISIBLE else View.GONE
        callLiveVideoCover.visibility = if (live) View.GONE else View.VISIBLE
        if (live && st.liveVideoWidth > 0 && st.liveVideoHeight > 0 &&
            (st.liveVideoWidth != lastLiveVideoW || st.liveVideoHeight != lastLiveVideoH)) {
            lastLiveVideoW = st.liveVideoWidth
            lastLiveVideoH = st.liveVideoHeight
            applyAspectFitMatrix(callLiveVideoView, lastLiveVideoW, lastLiveVideoH)
        }
        val assets = st.avatarAssets
        val clip = if (st.videoCallEnabled) null else when (st.callPhase) {
            CallPhase.CONNECTING, CallPhase.WAKING_VM -> assets.wakingClip
            CallPhase.THINKING -> assets.workingClip
            else -> assets.idleClip
        }
        showClip(callAvatarVideo, clip, assets)
        val still = !live && loadedStillBitmap != null
        if (still) callAvatarImage.setImageBitmap(loadedStillBitmap)
        callAvatarImage.visibility = if (still) View.VISIBLE else View.GONE
        val visualize = !live && !still && clip == null
        stageVisualizer.visibility = if (visualize) View.VISIBLE else View.GONE
        if (visualize) stageVisualizer.updateState(st.callPhase, st.micRms)
        val transcript = st.transcriptText.ifBlank {
            when {
                st.callPhase != CallPhase.LISTENING -> ""
                st.textChatActive -> ""
                else -> getString(R.string.call_prompt_speak)
            }
        }
        if (transcript != lastRenderedTranscript) {
            lastRenderedTranscript = transcript
            captionTextView.text = transcript
            if (!userScrolledUp) captionScrollView.post { captionScrollView.fullScroll(View.FOCUS_DOWN) }
        }
        bargeInBtn.visibility = if (st.callPhase == CallPhase.SPEAKING) View.VISIBLE else View.GONE
    }

    private fun renderSetup(st: EchoMuseUiState) {
        val step = st.effectiveSetupStep
        setupCloseBtn.visibility = if (st.hasSdkToken && st.isPaired) View.VISIBLE else View.GONE

        setupPrimaryBtn.background = roundedBg(if (step == 2 && st.pairingWindowOpen) 0xFFF59E0B.toInt() else mint, 30f)
        when (step) {
            1 -> {
                setupStepHeader.text = getString(R.string.setup_step1_header)
                setupTitle.text = getString(R.string.setup_step1_title)
                setupStatus.text = if (st.hasSdkToken) {
                    getString(R.string.setup_step1_registered, st.sdkTokenMasked, st.sdkTokenFingerprint)
                } else {
                    getString(R.string.setup_step1_prompt)
                }
                if (st.hasSdkToken) {
                    setupPrimaryBtn.text = getString(R.string.setup_step1_next)
                    setupPrimaryBtn.setOnClickListener { EchoMuseRuntime.openSetupStep(2) }
                    setupSecondaryBtn.visibility = View.VISIBLE
                    setupSecondaryBtn.text = getString(R.string.settings_action_change)
                    setupSecondaryBtn.setOnClickListener { showTokenInputDialog() }
                } else {
                    setupPrimaryBtn.text = getString(R.string.setup_step1_enter_on_screen)
                    setupPrimaryBtn.setOnClickListener { showTokenInputDialog() }
                    setupSecondaryBtn.visibility = View.GONE
                }

                setupHelpTitle.text = getString(R.string.setup_step1_help_title)
                setupHelp.text = getString(R.string.setup_step1_help_body)
            }
            2 -> {
                setupStepHeader.text = getString(R.string.setup_step2_header)
                setupTitle.text = "${st.bleName}"
                if (st.pairingWindowOpen) {
                    val mm = st.pairingRemainingSec / 60
                    val ss = st.pairingRemainingSec % 60
                    setupStatus.text = getString(R.string.setup_step2_open_status, mm, ss, st.pairingStatusText)
                    setupPrimaryBtn.text = getString(R.string.setup_step2_stop)

                    setupPrimaryBtn.setOnClickListener { EchoMuseRuntime.stopBlePairing() }
                } else {
                    setupStatus.text = st.pairingStatusText.ifEmpty {
                        if (st.needsPairingRepair) getString(R.string.setup_step2_repair_notice)
                        else getString(R.string.setup_step2_idle_notice)
                    }
                    setupPrimaryBtn.text = getString(
                        if (st.isPaired || st.needsPairingRepair) R.string.setup_step2_start_repair else R.string.setup_step2_start,
                    )
                    setupPrimaryBtn.setOnClickListener { EchoMuseRuntime.startBlePairing(force = st.isPaired) }
                }
                setupSecondaryBtn.visibility = View.VISIBLE
                setupSecondaryBtn.text = getString(R.string.setup_step2_back_token)
                setupSecondaryBtn.setOnClickListener {
                    EchoMuseRuntime.stopBlePairing()
                    EchoMuseRuntime.openSetupStep(1)
                }

                setupHelpTitle.text = getString(R.string.setup_step2_help_title)
                setupHelp.text = getString(R.string.setup_step2_help_body)
            }
            else -> {
                setupStepHeader.text = getString(R.string.setup_step3_header)
                setupTitle.text = getString(R.string.setup_step3_title, st.museName)
                setupStatus.text = getString(R.string.setup_step3_status, st.nodeId, st.linkStatusText)
                setupPrimaryBtn.text = getString(R.string.setup_step3_start)

                setupPrimaryBtn.setOnClickListener { EchoMuseRuntime.openSetupStep(null) }
                setupSecondaryBtn.visibility = View.GONE

                setupHelpTitle.text = getString(R.string.setup_step3_help_title)
                setupHelp.text = getString(R.string.setup_step3_help_body)
            }
        }
    }

    private fun renderSettings(st: EchoMuseUiState) {
        fun TextView.selectOption(selected: Boolean) {
            if (tag == selected) return
            tag = selected
            isSelected = selected
            setTextColor(if (selected) ink else Color.WHITE)
            background = if (selected) roundedBg(mint, 24f) else roundedBg(0x12FFFFFF, 24f, 0x2BFFFFFF, 1)
        }
        val selectedChat = st.chats?.selected
        chatButton.text = when (selectedChat) {
            null -> getString(R.string.settings_chat_load_error)
            ChatTargets.MAIN -> getString(R.string.chat_main) + "  ▾"
            else -> selectedChat + "  ▾"
        }
        chatButton.isEnabled = st.isPaired && st.chats != null
        wakeSwitch.isChecked = st.wakeWordEnabled
        peekSwitch.isChecked = st.peekEnabled
        sensitivityButtons.forEach { (level, button) -> button.selectOption(level == st.wakeSensitivity) }
        val activeMode = when {
            st.sttChatModeEnabled -> 2
            st.videoCallEnabled -> 1
            else -> 0
        }
        modeButtons.forEachIndexed { i, button -> button.selectOption(i == activeMode) }
        weatherLocationStatus.text = st.weather?.locationName ?: st.weatherLocationName
        deckStatus.text = if (st.deckConfigured) {
            getString(R.string.deck_status_configured)
        } else {
            getString(R.string.deck_status_unconfigured)
        }
        tokenStatus.text = if (st.hasSdkToken) getString(R.string.settings_token_registered) else getString(R.string.settings_token_unregistered)
        pairStatus.text = st.bleName + " • " + if (st.isPaired) st.linkStatusText else getString(R.string.settings_pair_disconnected)
    }

    private fun stillCacheKey(assets: AvatarAssets): String? {
        val file = assets.stillFile?.takeIf { it.isFile } ?: return null
        return "${assets.ownerKey}|${file.absolutePath}|${assets.revision}|${assets.stillVersion}|${file.lastModified()}|${file.length()}"
    }

    private fun ensureStillBitmapLoaded(assets: AvatarAssets) {
        val key = stillCacheKey(assets)
        if (key == loadedStillKey) return
        loadedStillKey = key
        val path = assets.stillFile?.takeIf { it.isFile }?.absolutePath
        loadedStillBitmap = if (path != null) {
            try {
                BitmapFactory.decodeFile(path)
            } catch (_: Exception) {
                null
            }
        } else {
            null
        }
    }

    private fun avatarVideo() = TextureView(this).apply {
        visibility = View.GONE
        isOpaque = false
        val view = this
        surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                if (resumed && view.isShown) renderState(EchoMuseRuntime.state.value)
            }

            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {
                if (view === clipTarget) clipPlayer?.let { applyAspectFitMatrix(view, it.videoWidth, it.videoHeight) }
            }

            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                if (view === clipTarget) releaseClip()
                return true
            }

            override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
        }
    }

    private fun showClip(view: TextureView, file: File?, assets: AvatarAssets) {
        view.visibility = if (file == null) View.GONE else View.VISIBLE
        if (view === clipTarget && playingClip == file && playingAssets == assets) return
        releaseClip()
        if (!resumed || file == null) return
        val texture = view.surfaceTexture ?: return
        val player = MediaPlayer()
        clipPlayer = player
        clipTarget = view
        playingClip = file
        playingAssets = assets
        try {
            player.setDataSource(file.absolutePath)
            val surface = Surface(texture)
            try {
                player.setSurface(surface)
            } finally {
                surface.release()
            }
            player.setVolume(0f, 0f)
            player.isLooping = true
            player.setOnVideoSizeChangedListener { mp, w, h ->
                if (mp === clipPlayer) applyAspectFitMatrix(view, w, h)
            }
            player.setOnPreparedListener { if (it === clipPlayer) it.start() }
            player.setOnErrorListener { mp, _, _ ->
                if (mp === clipPlayer) releaseClip()
                true
            }
            player.prepareAsync()
        } catch (_: Exception) {
            releaseClip()
        }
    }

    private fun releaseClip() {
        val player = clipPlayer
        clipPlayer = null
        clipTarget = null
        playingClip = null
        playingAssets = null
        player?.release()
    }

    private fun applyAspectFitMatrix(view: TextureView, videoW: Int, videoH: Int) {
        val vw = view.width.toFloat()
        val vh = view.height.toFloat()
        if (vw <= 0f || vh <= 0f || videoW <= 0 || videoH <= 0) return
        val videoAspect = videoW.toFloat() / videoH.toFloat()
        val viewAspect = vw / vh
        val scaleX: Float
        val scaleY: Float
        if (videoAspect > viewAspect) {
            scaleX = 1f
            scaleY = viewAspect / videoAspect
        } else {
            scaleX = videoAspect / viewAspect
            scaleY = 1f
        }
        val m = Matrix()
        m.setScale(scaleX, scaleY, vw / 2f, vh / 2f)
        view.setTransform(m)
    }

    private fun roundedOutline(radiusPx: Float): ViewOutlineProvider = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            outline.setRoundRect(0, 0, view.width, view.height, radiusPx)
        }
    }

    private fun roundedBg(
        fillColor: Int,
        radiusPx: Float,
        strokeColor: Int = 0,
        strokeWidthPx: Int = 0,
    ): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = radiusPx
        setColor(fillColor)
        if (strokeWidthPx > 0) setStroke(strokeWidthPx, strokeColor)
    }

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()
}
