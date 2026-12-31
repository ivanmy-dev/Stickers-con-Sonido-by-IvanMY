package com.consecity.stickerssonido

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Rect
import android.graphics.drawable.AnimatedImageDrawable
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import com.consecity.stickerssonido.databinding.ActivityMainBinding
import com.consecity.stickerssonido.debug.AppErrorLog
import com.consecity.stickerssonido.i18n.AppLocaleManager
import com.consecity.stickerssonido.media.ConverterWebViewController
import com.consecity.stickerssonido.media.InstagramExtractor
import com.consecity.stickerssonido.media.LocalKind
import com.consecity.stickerssonido.media.MediaSourceManager
import com.consecity.stickerssonido.media.RemoteMediaInfo
import com.consecity.stickerssonido.media.TempWorkDir
import com.consecity.stickerssonido.sticker.FitMode
import com.consecity.stickerssonido.sticker.StickerConverter
import com.consecity.stickerssonido.sticker.StickerResult
import com.consecity.stickerssonido.ui.CountryCodePicker
import com.consecity.stickerssonido.ui.CountryDialCode
import com.consecity.stickerssonido.update.AppReleaseInfo
import com.consecity.stickerssonido.update.AppUpdater
import com.consecity.stickerssonido.update.UpdateCheckResult
import com.consecity.stickerssonido.wa.WaConnectionState
import com.consecity.stickerssonido.wa.WaLinkingService
import com.consecity.stickerssonido.wa.WhatsAppWebViewBridge
import com.google.android.material.tabs.TabLayout
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var waBridge: WhatsAppWebViewBridge
    private lateinit var converterController: ConverterWebViewController

    private var remoteInfo: RemoteMediaInfo? = null
    private var localVisualUri: Uri? = null
    private var localVisualIsStillImage: Boolean = false
    private var localAudioUri: Uri? = null

    private var currentSticker: StickerResult? = null
    private var currentPairingCode: String? = null
    private var mediaPlayer: MediaPlayer? = null
    private var previewMpRef: MediaPlayer? = null
    private var isBusy: Boolean = false
    private var userWantsPreviewPlaying: Boolean = false
    private var previewStopsAtEndMarker: Boolean = true
    private var hasUserMovedPlayhead: Boolean = false
    private var initialRevealStarted: Boolean = false
    private var initialRevealCompleted: Boolean = false
    private var wasPreviouslyLinked: Boolean = false
    private var sessionReadyInUi: Boolean = false
    private var pairingConfirmJob: kotlinx.coroutines.Job? = null
    private var unlinkedAutoReloadTried: Boolean = false
    private var waLoadingDotsStep: Int = 1
    private var isWaLoadingDotsRunning: Boolean = false
    private var selectedCountry: CountryDialCode = CountryCodePicker.DEFAULT_CHILE
    private var updateCheckStarted: Boolean = false
    private var requiredUpdateRelease: AppReleaseInfo? = null
    private var isUpdateRequiredBlocking: Boolean = false
    private var downloadedUpdateApk: File? = null
    private var isDownloadingUpdate: Boolean = false
    private var waitingUnknownSourcesPermission: Boolean = false
    private var converterTabUnlocked: Boolean = false
    private var editorUnlocked: Boolean = false
    private var activeConverterUrl: String? = null

    private var sourceDurationSec: Double = 0.0
    private var sourceVisualWidth: Int = 0
    private var sourceVisualHeight: Int = 0
    private var autoMutedForStillImage: Boolean = false
    private var isSourcePreviewPrepared: Boolean = false
    private var lastSeekAtMs: Long = 0L
    private var ignorePlayheadUpdatesUntilMs: Long = 0L

    private val previewHandler = Handler(Looper.getMainLooper())
    private val previewLoopRunnable = object : Runnable {
        override fun run() {
            if (binding.sourceVideoView.isPlaying) {
                val curMs = binding.sourceVideoView.currentPosition
                val endSec = binding.unifiedTimeline.endSec
                val endMs = (endSec * 1000f).toInt()
                val totalSec = max(sourceDurationSec.toFloat(), binding.unifiedTimeline.totalDurationSec)
                val pastWait = System.currentTimeMillis() >= ignorePlayheadUpdatesUntilMs

                if (pastWait && previewStopsAtEndMarker && curMs >= endMs) {
                    pauseSourceVideoPreview()
                    binding.unifiedTimeline.setPlayhead(endSec)
                    updatePlayheadLabel(endSec.toDouble(), sourceDurationSec)
                    seekSourceVideoExact(endMs)
                    return
                }

                if (pastWait) {
                    val maxNeedleSec = if (previewStopsAtEndMarker) endSec else totalSec
                    val curSec = (curMs / 1000f).coerceIn(0f, maxNeedleSec)
                    binding.unifiedTimeline.setPlayhead(curSec)
                    updatePlayheadLabel(curSec.toDouble(), sourceDurationSec)
                }
                previewHandler.postDelayed(this, 60L)
            } else {
                userWantsPreviewPlaying = false
                binding.btnPreviewPlayPause.text = getString(R.string.btn_play)
            }
        }
    }

    private val waLoadingDotsRunnable = object : Runnable {
        override fun run() {
            if (!isWaLoadingDotsRunning) return
            waLoadingDotsStep = (waLoadingDotsStep % 3) + 1
            binding.tvWaStatus.text = getString(R.string.wa_status_loading_prefix) + ".".repeat(waLoadingDotsStep)
            previewHandler.postDelayed(this, 450L)
        }
    }

    private fun startWaLoadingDots() {
        if (isWaLoadingDotsRunning) return
        isWaLoadingDotsRunning = true
        waLoadingDotsStep = 1
        binding.tvWaStatus.text = getString(R.string.wa_status_loading_prefix) + "."
        previewHandler.removeCallbacks(waLoadingDotsRunnable)
        previewHandler.postDelayed(waLoadingDotsRunnable, 450L)
    }

    private fun stopWaLoadingDots() {
        isWaLoadingDotsRunning = false
        previewHandler.removeCallbacks(waLoadingDotsRunnable)
    }

    private val pickVisualLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onVisualUriSelected(uri)
    }

    private val pickAudioLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onAudioUriSelected(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        AppLocaleManager.applySavedLocale(this)
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null && !AppLocaleManager.consumeLocaleSwitchPending()) {
            AppErrorLog.clear()
        }
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnLanguagePicker.text = "${AppLocaleManager.currentOption(this).shortCode} ▾"
        binding.btnLanguagePicker.setOnClickListener {
            AppLocaleManager.showLanguageDialog(this)
        }
        setupSystemBarsInsets()

        waBridge = WhatsAppWebViewBridge(this)
        waBridge.attachWebView(binding.waWebView)

        converterController = ConverterWebViewController(
            context = this,
            webView = binding.converterWebView,
            progressBar = binding.pbConverter,
            onHttpMp4Captured = { mp4Url, fallbackUrls, userAgent, cookie, refererUrl, srcUrl ->
                binding.tabLayout.getTabAt(0)?.select()
                captureMp4FromConverterUrl(mp4Url, fallbackUrls, userAgent, cookie, refererUrl, srcUrl)
            },
            onBlobMp4Captured = { bytes, srcUrl ->
                binding.tabLayout.getTabAt(0)?.select()
                captureBlobMp4FromConverter(bytes, srcUrl)
            },
            onCaptureFailed = { reason ->
                binding.tvConverterBanner.text = reason
                binding.tabLayout.getTabAt(1)?.select()
                toast(reason)
            }
        )

        setupTabs()
        binding.tabLayout.getTabAt(1)?.view?.visibility = View.GONE
        binding.btnCountryCode.text = selectedCountry.buttonLabel()
        setupActions()
        setupUnifiedTimeline()
        setupCropControls()
        setSourceExpanded(true)
        setEditorUnlocked(false)
        observeWaState()
        observeDebugLog()
        refreshCacheInfo()
        checkRequiredUpdateOnStartup()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (binding.tabLayout.selectedTabPosition == 1) {
                    if (binding.converterWebView.canGoBack()) {
                        binding.converterWebView.goBack()
                    } else {
                        binding.tabLayout.getTabAt(0)?.select()
                    }
                    return
                }
                isEnabled = false
                onBackPressedDispatcher.onBackPressed()
                isEnabled = true
            }
        })

        handleShareIntent(intent)
    }

    private fun setupSystemBarsInsets() {
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
        val basePad = (14 * resources.displayMetrics.density).toInt()
        val footerVertPad = (10 * resources.displayMetrics.density).toInt()
        binding.mainScroll.clipToPadding = false

        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            binding.topHeaderBar.setPadding(
                binding.topHeaderBar.paddingLeft,
                bars.top,
                binding.topHeaderBar.paddingRight,
                binding.topHeaderBar.paddingBottom
            )
            binding.mainScroll.setPadding(
                binding.mainScroll.paddingLeft,
                basePad,
                binding.mainScroll.paddingRight,
                basePad
            )
            binding.mainFooter.setPadding(
                binding.mainFooter.paddingLeft,
                footerVertPad,
                binding.mainFooter.paddingRight,
                footerVertPad + bars.bottom
            )
            binding.converterContainer.setPadding(
                0,
                0,
                0,
                bars.bottom
            )
            binding.fallbackBar.setPadding(
                binding.fallbackBar.paddingLeft,
                bars.top,
                binding.fallbackBar.paddingRight,
                binding.fallbackBar.paddingBottom
            )
            insets
        }
    }

    private fun setupTabs() {
        binding.tabLayout.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab?) {
                hideKeyboard()
                val showConverter = tab?.position == 1
                if (showConverter && (!waBridge.connectionState.value.isReady || !converterTabUnlocked)) {
                    if (!waBridge.connectionState.value.isReady) {
                        toast(getString(R.string.toast_link_wa_first))
                    }
                    binding.tabLayout.getTabAt(0)?.select()
                    return
                }
                binding.mainTabScreen.visibility = if (showConverter) View.GONE else View.VISIBLE
                binding.converterContainer.visibility = if (showConverter) View.VISIBLE else View.GONE
                if (showConverter) {
                    converterController.ensureAttached()
                }
            }

            override fun onTabUnselected(tab: TabLayout.Tab?) = Unit
            override fun onTabReselected(tab: TabLayout.Tab?) = Unit
        })
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.action == MotionEvent.ACTION_DOWN) {
            val focused = currentFocus
            if (focused is EditText && !isTouchOnEditText(window.decorView, ev.rawX.toInt(), ev.rawY.toInt())) {
                hideKeyboard(focused)
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun isTouchOnEditText(view: View, x: Int, y: Int): Boolean {
        if (!view.isShown) return false
        if (view is EditText) {
            val rect = Rect()
            view.getGlobalVisibleRect(rect)
            return rect.contains(x, y)
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                if (isTouchOnEditText(view.getChildAt(i), x, y)) return true
            }
        }
        return false
    }

    private fun hideKeyboard(target: View? = currentFocus) {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
        val token = target?.windowToken ?: window.decorView.windowToken
        imm?.hideSoftInputFromWindow(token, 0)
        if (target is EditText) {
            target.clearFocus()
        }
        binding.mainContentRoot.requestFocus()
    }

    override fun onResume() {
        super.onResume()
        if (waitingUnknownSourcesPermission) {
            waitingUnknownSourcesPermission = false
            val apk = downloadedUpdateApk
            if (apk != null && apk.exists() && packageManager.canRequestPackageInstalls()) {
                runCatching {
                    AppUpdater.launchApkInstaller(this, apk)
                }.onFailure { err ->
                    toast(getString(R.string.toast_update_download_err, err.message.orEmpty()))
                }
            }
        }
        if (!isUpdateRequiredBlocking) {
            waBridge.onHostResume(binding.waWebView)
            val st = waBridge.connectionState.value
            if (!st.isReady && !st.needsPairing && st.statusText.startsWith("Cargando")) {
                startWaLoadingDots()
            }
        }
    }

    override fun onPause() {
        pauseSourceVideoPreview()
        stopStickerPlayback()
        stopWaLoadingDots()
        super.onPause()
    }

    override fun onStop() {
        pauseSourceVideoPreview()
        stopStickerPlayback()
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShareIntent(intent)
    }

    override fun onDestroy() {
        pairingConfirmJob?.cancel()
        waBridge.detach()
        WaLinkingService.stop(this)
        pauseSourceVideoPreview()
        stopWaLoadingDots()
        stopPreviewAudio()
        TempWorkDir.purgeAll(this)
        if (isFinishing && !isChangingConfigurations) {
            AppErrorLog.clear()
        }
        super.onDestroy()
    }

    private fun setupActions() {
        binding.btnCountryCode.setOnClickListener {
            CountryCodePicker.showPickerDialog(this) { chosen ->
                selectedCountry = chosen
                binding.btnCountryCode.text = chosen.buttonLabel()
            }
        }
        binding.btnGetPairingCode.setOnClickListener { requestPairingCode() }
        binding.btnCopyAndOpenWa.setOnClickListener { copyCodeAndOpenWhatsApp() }
        binding.btnOpenFallback.setOnClickListener { setFallbackVisible(true) }
        binding.btnCloseFallback.setOnClickListener { setFallbackVisible(false) }

        binding.btnWaReload.setOnClickListener {
            pairingConfirmJob?.cancel()
            sessionReadyInUi = false
            currentPairingCode = null
            binding.pairingCodeBox.visibility = View.GONE
            binding.pairingErrorBox.visibility = View.GONE
            binding.waWebView.keepVisibleInBackground = false
            waBridge.reload(binding.waWebView)
        }

        binding.btnWaReloadVerifying.setOnClickListener {
            pairingConfirmJob?.cancel()
            sessionReadyInUi = false
            waBridge.reload(binding.waWebView)
            toast(getString(R.string.wa_status_loading_prefix) + "...")
        }

        binding.btnWaReloadConnected.setOnClickListener {
            sessionReadyInUi = false
            waBridge.reload(binding.waWebView)
            toast(getString(R.string.toast_reloading_wa))
        }

        binding.btnWaLogout.setOnClickListener {
            val dlg = AlertDialog.Builder(this)
                .setTitle(getString(R.string.dialog_unlink_title))
                .setMessage(getString(R.string.dialog_unlink_msg))
                .setPositiveButton(getString(R.string.dialog_unlink_confirm)) { _, _ ->
                    pairingConfirmJob?.cancel()
                    unlinkedAutoReloadTried = false
                    currentPairingCode = null
                    binding.pairingCodeBox.visibility = View.GONE
                    binding.pairingErrorBox.visibility = View.GONE
                    binding.waWebView.keepVisibleInBackground = false
                    wasPreviouslyLinked = false
                    sessionReadyInUi = false
                    activeConverterUrl = null
                    remoteInfo = null
                    localVisualUri = null
                    setConverterTabUnlocked(false)
                    setEditorUnlocked(false)
                    getSharedPreferences("wa_link_prefs", MODE_PRIVATE)
                        .edit().putBoolean("was_linked", false).apply()
                    waBridge.clearSession(binding.waWebView)
                }
                .setNegativeButton(getString(R.string.btn_cancel), null)
                .show()
            dlg.getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(
                ContextCompat.getColor(this, R.color.ivan_danger_text)
            )
        }

        binding.btnToggleCustomize.setOnClickListener {
            val open = binding.customizePanel.visibility != View.VISIBLE
            binding.customizePanel.visibility = if (open) View.VISIBLE else View.GONE
            binding.btnToggleCustomize.text = getString(
                if (open) R.string.btn_customize_open else R.string.btn_customize_closed
            )
        }

        binding.etUrl.doAfterTextChanged { editable ->
            val extracted = MediaSourceManager.extractUrl(editable?.toString())
            val matchesActiveFallback = extracted != null && activeConverterUrl != null &&
                MediaSourceManager.normalizeUrl(extracted) == activeConverterUrl
            val shouldUnlockConv = extracted != null && (MediaSourceManager.isInstagramUrl(extracted) || matchesActiveFallback)
            if (!shouldUnlockConv && matchesActiveFallback.not()) {
                activeConverterUrl = null
            }
            setConverterTabUnlocked(shouldUnlockConv)

            val hasAnySource = extracted != null || localVisualUri != null || remoteInfo != null
            setEditorUnlocked(hasAnySource, expandOnUnlock = extracted != null)
        }

        binding.etUrl.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE || actionId == EditorInfo.IME_ACTION_GO ||
                actionId == EditorInfo.IME_ACTION_SEARCH) {
                hideKeyboard(binding.etUrl)
                true
            } else {
                false
            }
        }

        binding.btnPaste.setOnClickListener {
            hideKeyboard()
            val cb = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            val clipText = cb.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()
            val url = MediaSourceManager.extractUrl(clipText) ?: clipText.orEmpty()
            if (url.isBlank()) {
                toast(getString(R.string.toast_clipboard_empty))
            } else {
                binding.etUrl.setText(url)
            }
        }

        binding.btnProbeUrl.setOnClickListener {
            hideKeyboard()
            val url = MediaSourceManager.extractUrl(binding.etUrl.text?.toString())
            if (url == null) {
                toast(getString(R.string.toast_invalid_url))
                return@setOnClickListener
            }
            probeRemoteUrl(url)
        }

        binding.btnPickMedia.setOnClickListener {
            pickVisualLauncher.launch(arrayOf("video/*", "image/*"))
        }

        binding.btnPickAudio.setOnClickListener {
            pickAudioLauncher.launch(arrayOf("audio/*", "video/*"))
        }

        binding.btnClearExtraAudio.setOnClickListener {
            localAudioUri = null
            binding.extraAudioRow.visibility = View.GONE
            binding.swMuteVideoOriginal.isChecked = false
            syncPreviewAudioVolume()
            toast(getString(R.string.toast_extra_audio_removed))
        }

        binding.btnConvPaste.setOnClickListener {
            val url = MediaSourceManager.extractUrl(binding.etUrl.text?.toString())
            converterController.pasteUrl(url)
        }
        binding.btnConvGrabVideo.setOnClickListener { converterController.captureVisibleVideoFromPage() }
        binding.btnConvSssInsta.setOnClickListener {
            converterController.loadSite(ConverterWebViewController.SITE_SSSINSTA, MediaSourceManager.extractUrl(binding.etUrl.text?.toString()))
        }
        binding.btnConvSaveClip.setOnClickListener {
            converterController.loadSite(ConverterWebViewController.SITE_SAVECLIP, MediaSourceManager.extractUrl(binding.etUrl.text?.toString()))
        }
        binding.btnConvSssTik.setOnClickListener {
            converterController.loadSite(ConverterWebViewController.SITE_SSSTIK, MediaSourceManager.extractUrl(binding.etUrl.text?.toString()))
        }
        binding.btnConvSaveFrom.setOnClickListener {
            converterController.loadSite(ConverterWebViewController.SITE_SAVEFROM, MediaSourceManager.extractUrl(binding.etUrl.text?.toString()))
        }
        binding.btnConvReload.setOnClickListener { converterController.reload() }

        binding.btnPreviewPlayPause.setOnClickListener {
            toggleSourceVideoPreview()
        }

        binding.btnGenerate.setOnClickListener { generateSticker() }
        binding.btnPlayAudio.setOnClickListener { playStickerAudioPreview() }
        binding.btnSendSelf.setOnClickListener { sendCurrentSticker() }

        binding.btnCleanCache.setOnClickListener {
            stopSourceVideoBeforePurge()
            TempWorkDir.purgeAll(this)
            refreshCacheInfo()
            toast(getString(R.string.toast_temp_cleared))
        }

        binding.swMuteVideoOriginal.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked && binding.swMuteAudio.isChecked) {
                binding.swMuteAudio.isChecked = false
            }
            syncPreviewAudioVolume()
        }

        binding.swMuteAudio.setOnCheckedChangeListener { _, isMuted ->
            if (isMuted && binding.swMuteVideoOriginal.isChecked) {
                binding.swMuteVideoOriginal.isChecked = false
            }
            syncPreviewAudioVolume()
        }

        binding.btnUpdateExtractor.setOnClickListener { updateExtractor() }
        binding.btnUpdateAppNow.setOnClickListener {
            val rel = requiredUpdateRelease ?: return@setOnClickListener
            val existingApk = downloadedUpdateApk
            if (existingApk != null && existingApk.exists()) {
                installDownloadedUpdate(existingApk)
                return@setOnClickListener
            }
            if (!AppUpdater.isAllowedDownloadUrl(rel.apkUrl) || !rel.apkUrl.contains(".apk", ignoreCase = true)) {
                runCatching {
                    AppUpdater.openReleaseDownload(this, rel)
                    toast(getString(R.string.toast_opening_browser_update))
                }.onFailure { err ->
                    toast(getString(R.string.toast_browser_error, err.message.orEmpty()))
                }
                return@setOnClickListener
            }
            startInAppUpdateDownload(rel)
        }

        binding.btnUpdateInBrowser.setOnClickListener {
            val rel = requiredUpdateRelease ?: return@setOnClickListener
            runCatching {
                AppUpdater.openReleaseDownload(this, rel)
                toast(getString(R.string.toast_opening_browser_update))
            }.onFailure { err ->
                toast(getString(R.string.toast_browser_error, err.message.orEmpty()))
            }
        }

        binding.btnToggleDebugLog.setOnClickListener {
            val open = binding.debugLogBody.visibility != View.VISIBLE
            setDebugLogExpanded(open)
        }

        binding.btnCopyDebugLog.setOnClickListener {
            val text = AppErrorLog.logText.value
            if (text.isBlank()) {
                toast(getString(R.string.toast_no_logs))
                return@setOnClickListener
            }
            val cb = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            cb.setPrimaryClip(ClipData.newPlainText("Stickers con Sonido Log", text))
            toast(getString(R.string.toast_logs_copied))
        }

        binding.btnClearDebugLog.setOnClickListener {
            AppErrorLog.clear()
            setDebugLogExpanded(false)
            toast(getString(R.string.toast_logs_cleared))
        }
    }

    private fun openConverterTabForUrl(url: String?, bannerText: String? = null) {
        if (!url.isNullOrBlank()) {
            val cb = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            cb.setPrimaryClip(ClipData.newPlainText("Video Link", url))
        }
        activeConverterUrl = url?.let { MediaSourceManager.normalizeUrl(it) }
        setConverterTabUnlocked(true)
        binding.tvConverterBanner.text = bannerText ?: getString(R.string.converter_steps_text)
        binding.tabLayout.getTabAt(1)?.select()
        converterController.openForUrl(url)
    }

    private fun captureBlobMp4FromConverter(bytes: ByteArray, sourceUrlLabel: String) {
        if (isBusy) {
            AppErrorLog.e("Converter", "Blob MP4 ignorado porque isBusy=true (size=${bytes.size})")
            return
        }
        AppErrorLog.i("Converter", "Blob MP4 recibido: ${bytes.size} bytes, src=${sourceUrlLabel.take(100)}")
        binding.sendSuccessBox.visibility = View.GONE
        lifecycleScope.launch {
            isBusy = true
            setInputsEnabled(false)
            setAnalyzeProgress(true, 60, getString(R.string.status_processing_mp4))
            try {
                stopSourceVideoBeforePurge()
                TempWorkDir.purgePreview(this@MainActivity)
                val previewFile = TempWorkDir.previewFile(this@MainActivity)
                withContext(Dispatchers.IO) {
                    previewFile.writeBytes(bytes)
                }
                loadConverterPreviewFile(previewFile, sourceUrlLabel)
                setAnalyzeProgress(true, 100, getString(R.string.status_mp4_ready))
            } catch (e: Throwable) {
                TempWorkDir.purgePreview(this@MainActivity)
                AppErrorLog.e("Converter", "Error leyendo blob MP4 (${bytes.size} bytes)", e)
                toast(getString(R.string.toast_video_read_err, e.message.orEmpty()))
            } finally {
                refreshCacheInfo()
                isBusy = false
                setInputsEnabled(true)
                setAnalyzeProgress(false, 0, "")
            }
        }
    }

    private fun captureMp4FromConverterUrl(
        mp4Url: String,
        fallbackUrls: List<String>,
        userAgent: String?,
        cookie: String,
        refererUrl: String,
        sourceUrlLabel: String
    ) {
        if (isBusy) {
            AppErrorLog.e("Converter", "MP4 URL ignorada porque isBusy=true (url=${mp4Url.take(120)})")
            return
        }
        val httpCandidates = (listOf(mp4Url) + fallbackUrls.filter { !it.startsWith("blob:", ignoreCase = true) }).distinct()
        val blobFallback = fallbackUrls.firstOrNull { it.startsWith("blob:", ignoreCase = true) }
        AppErrorLog.i(
            "Converter",
            "Iniciando descarga MP4 (http=${httpCandidates.size}, blob=${blobFallback != null}): url=${mp4Url.take(140)} | referer=${refererUrl.take(80)}"
        )
        binding.sendSuccessBox.visibility = View.GONE
        lifecycleScope.launch {
            isBusy = true
            setInputsEnabled(false)
            setAnalyzeProgress(true, 15, getString(R.string.status_downloading_converter_mp4))
            var handedOffToBlob = false
            try {
                stopSourceVideoBeforePurge()
                TempWorkDir.purgePreview(this@MainActivity)
                val previewFile = TempWorkDir.previewFile(this@MainActivity)
                var lastErr: Throwable? = null
                var downloaded = false

                for ((idx, candUrl) in httpCandidates.withIndex()) {
                    val headers = buildConverterDownloadHeaders(candUrl, userAgent, cookie, refererUrl)
                    try {
                        withContext(Dispatchers.IO) {
                            InstagramExtractor.downloadDirectMp4(candUrl, headers, previewFile) { pct, _ ->
                                setAnalyzeProgress(true, pct.toInt().coerceIn(15, 95), getString(R.string.status_downloading_mp4_short))
                            }
                        }
                        if (previewFile.exists() && previewFile.length() >= 1024L) {
                            downloaded = true
                            if (idx > 0) {
                                AppErrorLog.i("Converter", "Respaldo #$idx exitoso: ${candUrl.take(140)}")
                            }
                            break
                        }
                    } catch (e: Throwable) {
                        lastErr = e
                        previewFile.delete()
                        AppErrorLog.i("Converter", "Falló candidato #$idx (${candUrl.take(100)}): ${e.message}")
                    }
                }

                if (!downloaded) {
                    if (blobFallback != null) {
                        AppErrorLog.i("Converter", "Probando captura desde blob del reproductor...")
                        handedOffToBlob = true
                        isBusy = false
                        setInputsEnabled(true)
                        setAnalyzeProgress(false, 0, "")
                        converterController.captureBlobUrl(blobFallback)
                        return@launch
                    }
                    val webViewFetchCandidates = httpCandidates.filter {
                        !it.contains("api.sssgram.com/st-tik/token/", ignoreCase = true)
                    }
                    if (webViewFetchCandidates.isNotEmpty()) {
                        AppErrorLog.i("Converter", "Probando descarga desde caché/fetch interno del convertidor (${webViewFetchCandidates.size})...")
                        handedOffToBlob = true
                        isBusy = false
                        setInputsEnabled(true)
                        setAnalyzeProgress(false, 0, "")
                        converterController.captureUrlsViaWebViewFetch(webViewFetchCandidates)
                        return@launch
                    }
                    throw (lastErr ?: IllegalStateException("El archivo descargado no contiene un video válido"))
                }

                loadConverterPreviewFile(previewFile, sourceUrlLabel)
                setAnalyzeProgress(true, 100, getString(R.string.status_mp4_ready))
            } catch (e: Throwable) {
                TempWorkDir.purgePreview(this@MainActivity)
                AppErrorLog.e(
                    "Converter",
                    "Falló captureMp4FromConverterUrl (candidatos=${httpCandidates.size}, url=${mp4Url.take(140)})",
                    e
                )
                toast(getString(R.string.toast_capture_mp4_err, e.message.orEmpty()))
            } finally {
                if (!handedOffToBlob) {
                    refreshCacheInfo()
                    isBusy = false
                    setInputsEnabled(true)
                    setAnalyzeProgress(false, 0, "")
                }
            }
        }
    }

    private fun buildConverterDownloadHeaders(
        targetUrl: String,
        userAgent: String?,
        cookie: String,
        refererUrl: String
    ): Map<String, String> = buildMap {
        if (!userAgent.isNullOrBlank()) put("User-Agent", userAgent)
        val lower = targetUrl.lowercase(Locale.ROOT)
        when {
            lower.contains("cdninstagram.com") || lower.contains("fbcdn.net") -> {
                put("Referer", "")
            }
            lower.contains("tiktokcdn") || lower.contains("muscdn") || lower.contains("byteoversea") -> {
                put("Referer", "https://www.tiktok.com/")
            }
            else -> {
                if (cookie.isNotBlank()) put("Cookie", cookie)
                if (refererUrl.isNotBlank()) put("Referer", refererUrl)
                val parsedRef = runCatching { Uri.parse(refererUrl) }.getOrNull()
                if (parsedRef?.scheme != null && parsedRef.host != null) {
                    put("Origin", "${parsedRef.scheme}://${parsedRef.host}")
                }
            }
        }
    }

    private suspend fun loadConverterPreviewFile(previewFile: File, sourceUrlLabel: String) {
        val meta = withContext(Dispatchers.IO) {
            MediaSourceManager.inspectLocalFile(previewFile, "Video de convertidor", "video/mp4")
        }
        val info = RemoteMediaInfo(
            url = MediaSourceManager.normalizeUrl(sourceUrlLabel),
            title = getString(R.string.converter_video_title),
            durationSec = meta.durationSec,
            extractor = "Convertidor MP4",
            thumbnailUrl = null,
            previewStreamUrl = null,
            previewHeaders = emptyMap(),
            localPreviewFile = previewFile
        )
        remoteInfo = info
        localVisualUri = null
        localVisualIsStillImage = false
        binding.swStillMode.isChecked = false
        binding.etUrl.setText(info.url)

        setupSourceVideoPreview(Uri.fromFile(previewFile), emptyMap(), meta.durationSec)
        setEditorUnlocked(true, expandOnUnlock = true)
        setEditorExpanded(true)
        binding.tvSourceSummary.text = buildString {
            append(getString(R.string.converter_summary_ready))
            if (meta.durationSec > 0) {
                append(getString(R.string.duration_suffix, String.format(Locale.US, "%.1f", meta.durationSec)))
            }
        }
    }

    private fun setupUnifiedTimeline() {
        binding.unifiedTimeline.onRangeChanged = { s, e, activeThumb, fromUser ->
            if (fromUser) {
                val dur = (e - s).coerceIn(0.5f, 60f)
                binding.etStartSec.setText(String.format(Locale.US, "%.1f", s))
                binding.etDurationSec.setText(String.format(Locale.US, "%.1f", dur))
                updateRangeLabel(s.toDouble(), e.toDouble())

                val seekTargetSec = if (activeThumb == 1) e else s
                val now = System.currentTimeMillis()
                if (isSourcePreviewPrepared && now - lastSeekAtMs > 100L) {
                    lastSeekAtMs = now
                    seekSourceVideoExact((seekTargetSec * 1000f).toInt())
                }
            }
        }

        binding.unifiedTimeline.onPlayheadChanged = { sec, fromUser ->
            if (fromUser) {
                hasUserMovedPlayhead = true
                updatePlayheadLabel(sec.toDouble(), sourceDurationSec)
                val now = System.currentTimeMillis()
                if (isSourcePreviewPrepared && now - lastSeekAtMs > 90L) {
                    lastSeekAtMs = now
                    seekSourceVideoExact((sec * 1000f).toInt())
                }
            }
        }

        binding.unifiedTimeline.onScrubStart = {
            pauseSourceVideoPreview()
        }

        binding.unifiedTimeline.onScrubStop = { _, targetSec ->
            if (isSourcePreviewPrepared) {
                seekSourceVideoExact((targetSec * 1000f).toInt())
            }
        }

        binding.btnSetStartHere.setOnClickListener {
            val total = max(0.5f, binding.unifiedTimeline.totalDurationSec)
            val newStart = ((binding.unifiedTimeline.playheadSec * 10f).roundToInt() / 10f)
                .coerceIn(0f, max(0f, total - 0.5f))
            val curDur = (binding.unifiedTimeline.endSec - binding.unifiedTimeline.startSec).coerceIn(0.5f, 60f)
            val newEnd = (newStart + curDur).coerceIn(newStart + 0.5f, total)
            binding.unifiedTimeline.setRange(newStart, newEnd, notify = false)
            val finalDur = (newEnd - newStart).coerceIn(0.5f, 60f)
            binding.etStartSec.setText(String.format(Locale.US, "%.1f", newStart))
            binding.etDurationSec.setText(String.format(Locale.US, "%.1f", finalDur))
            updateRangeLabel(newStart.toDouble(), newEnd.toDouble())
            toast(getString(R.string.toast_start_set, formatMmSs(newStart.toDouble())))
        }

        binding.btnSetEndHere.setOnClickListener {
            val total = max(0.5f, binding.unifiedTimeline.totalDurationSec)
            val newEnd = ((binding.unifiedTimeline.playheadSec * 10f).roundToInt() / 10f)
                .coerceIn(0.5f, total)
            var newStart = binding.unifiedTimeline.startSec
            if (newEnd - newStart < 0.5f) {
                newStart = max(0f, newEnd - 0.5f)
            } else if (newEnd - newStart > 60f) {
                newStart = newEnd - 60f
            }
            binding.unifiedTimeline.setRange(newStart, newEnd, notify = false)
            val finalDur = (newEnd - newStart).coerceIn(0.5f, 60f)
            binding.etStartSec.setText(String.format(Locale.US, "%.1f", newStart))
            binding.etDurationSec.setText(String.format(Locale.US, "%.1f", finalDur))
            updateRangeLabel(newStart.toDouble(), newEnd.toDouble())
            toast(getString(R.string.toast_end_set, formatMmSs(newEnd.toDouble())))
        }
    }

    private fun configureTimeline(totalDurationSec: Double) {
        val total = max(1.0, totalDurationSec)
        sourceDurationSec = total
        val start = 0.0
        val end = min(total, 6.0).coerceAtLeast(min(total, 0.5))
        val dur = (end - start).coerceAtLeast(0.5)
        val center = (((start + end) / 2.0) * 10.0).roundToInt() / 10.0
        hasUserMovedPlayhead = false

        binding.unifiedTimeline.configure(total.toFloat(), start.toFloat(), end.toFloat(), center.toFloat())
        binding.etStartSec.setText(String.format(Locale.US, "%.1f", start))
        binding.etDurationSec.setText(String.format(Locale.US, "%.1f", dur))
        updateRangeLabel(start, end)
        updatePlayheadLabel(center, total)
    }

    private fun seekSourceVideoExact(ms: Int) {
        val clampedMs = ms.coerceAtLeast(0)
        ignorePlayheadUpdatesUntilMs = System.currentTimeMillis() + 260L
        val mp = previewMpRef
        if (mp != null) {
            runCatching {
                mp.seekTo(clampedMs.toLong(), MediaPlayer.SEEK_CLOSEST)
            }.onFailure {
                binding.sourceVideoView.seekTo(clampedMs)
            }
        } else {
            binding.sourceVideoView.seekTo(clampedMs)
        }
    }

    private fun setupCropControls() {
        binding.btnToggleSourceCard.setOnClickListener {
            setSourceExpanded(binding.sourceCardBody.visibility != View.VISIBLE)
        }
        binding.sourceHeaderRow.setOnClickListener {
            setSourceExpanded(binding.sourceCardBody.visibility != View.VISIBLE)
        }
        binding.btnToggleEditorCard.setOnClickListener {
            if (!editorUnlocked) {
                toast(getString(R.string.toast_need_source))
                return@setOnClickListener
            }
            setEditorExpanded(binding.editorCardBody.visibility != View.VISIBLE)
        }
        binding.editorHeaderRow.setOnClickListener {
            if (!editorUnlocked) {
                toast(getString(R.string.toast_need_source))
                return@setOnClickListener
            }
            setEditorExpanded(binding.editorCardBody.visibility != View.VISIBLE)
        }

        binding.editorSectionToggle.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            binding.panelTime.visibility = if (checkedId == R.id.btnTabTime) View.VISIBLE else View.GONE
            binding.panelCrop.visibility = if (checkedId == R.id.btnTabCrop) View.VISIBLE else View.GONE
            if (checkedId == R.id.btnTabCrop && binding.toggleFitMode.checkedButtonId != R.id.btnFitCrop) {
                binding.toggleFitMode.check(R.id.btnFitCrop)
            }
        }

        binding.toggleFitMode.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            val isCrop = checkedId == R.id.btnFitCrop
            binding.cropOverlay.visibility = if (isCrop) View.VISIBLE else View.GONE
            if (isCrop) {
                val vw = previewMpRef?.videoWidth?.takeIf { it > 0 } ?: sourceVisualWidth
                val vh = previewMpRef?.videoHeight?.takeIf { it > 0 } ?: sourceVisualHeight
                if (vw > 0 && vh > 0) {
                    binding.cropOverlay.setVideoAspect(vw, vh, resetBox = false)
                }
            }
        }

        binding.btnResetCrop.setOnClickListener {
            binding.toggleFitMode.check(R.id.btnFitCrop)
            binding.cropOverlay.visibility = View.VISIBLE
            binding.cropOverlay.resetCrop()
        }
    }

    private fun updatePlayheadLabel(currentSec: Double, totalSec: Double) {
        binding.tvPlayheadTime.text = "${formatMmSs(currentSec)} / ${formatMmSs(totalSec)}"
    }

    private fun stopSourceVideoBeforePurge() {
        pauseSourceVideoPreview()
        isSourcePreviewPrepared = false
        previewMpRef = null
        sourceVisualWidth = 0
        sourceVisualHeight = 0
        binding.sourceImageView.setImageDrawable(null)
        binding.sourceImageView.visibility = View.GONE
        runCatching { binding.sourceVideoView.stopPlayback() }
    }

    private fun updateRangeLabel(startSec: Double, endSec: Double) {
        val dur = max(0.0, endSec - startSec)
        binding.tvRangeLabel.text = "${formatMmSs(startSec)} – ${formatMmSs(endSec)} (${String.format(Locale.US, "%.1f", dur)}s)"
    }

    private fun formatMmSs(sec: Double): String {
        val s = max(0.0, sec)
        val m = (s / 60.0).toInt()
        val rem = s - m * 60.0
        return String.format(Locale.US, "%d:%04.1f", m, rem)
    }

    private fun setupSourceVideoPreview(uri: Uri, headers: Map<String, String>, knownDurationSec: Double) {
        pauseSourceVideoPreview()
        isSourcePreviewPrepared = false
        previewMpRef = null
        binding.sourceVideoContainer.visibility = View.VISIBLE
        binding.videoTimelineControls.visibility = View.VISIBLE
        binding.sourceImageView.setImageDrawable(null)
        binding.sourceImageView.visibility = View.GONE
        binding.sourceVideoView.visibility = View.VISIBLE
        binding.pbVideoLoading.visibility = View.VISIBLE
        binding.btnPreviewPlayPause.text = getString(R.string.btn_play)
        binding.sourceVideoView.setBackgroundColor(Color.BLACK)
        binding.editorSectionToggle.check(R.id.btnTabTime)

        if (knownDurationSec > 0.0) {
            configureTimeline(knownDurationSec)
        } else {
            configureTimeline(15.0)
        }

        binding.sourceVideoView.setOnPreparedListener { mp ->
            previewMpRef = mp
            sourceVisualWidth = mp.videoWidth
            sourceVisualHeight = mp.videoHeight
            binding.pbVideoLoading.visibility = View.GONE
            binding.sourceVideoView.setBackgroundColor(Color.TRANSPARENT)
            isSourcePreviewPrepared = true
            runCatching { mp.setVideoScalingMode(MediaPlayer.VIDEO_SCALING_MODE_SCALE_TO_FIT) }
            binding.cropOverlay.setVideoAspect(mp.videoWidth, mp.videoHeight, resetBox = true)

            val realDurSec = mp.duration / 1000.0
            if (realDurSec > 0.5 && (knownDurationSec <= 0.0 || abs(realDurSec - sourceDurationSec) > 1.0)) {
                configureTimeline(realDurSec)
                binding.tvSourceSummary.text = buildString {
                    val base = remoteInfo?.let { "[${it.extractor}] ${it.title}" } ?: getString(R.string.video_ready_label)
                    append(base)
                    append(getString(R.string.duration_suffix, String.format(Locale.US, "%.1f", realDurSec)))
                }
            }

            // Fuerza a Android SurfaceView a dibujar el primer cuadro real (evita pantalla negra inicial)
            val startMs = (binding.unifiedTimeline.startSec * 1000f).toInt().coerceAtLeast(100)
            runCatching { mp.setVolume(0f, 0f) }
            seekSourceVideoExact(startMs)
            binding.sourceVideoView.start()
            previewHandler.postDelayed({
                if (!userWantsPreviewPlaying) {
                    runCatching {
                        if (binding.sourceVideoView.isPlaying) binding.sourceVideoView.pause()
                        seekSourceVideoExact(startMs)
                        syncPreviewAudioVolume(mp)
                    }
                }
            }, 90L)
        }

        binding.sourceVideoView.setOnCompletionListener {
            pauseSourceVideoPreview()
            val total = max(sourceDurationSec.toFloat(), binding.unifiedTimeline.totalDurationSec)
            val stopSec = if (previewStopsAtEndMarker) binding.unifiedTimeline.endSec else total
            binding.unifiedTimeline.setPlayhead(stopSec)
            updatePlayheadLabel(stopSec.toDouble(), sourceDurationSec)
        }

        binding.sourceVideoView.setOnErrorListener { _, what, extra ->
            binding.pbVideoLoading.visibility = View.GONE
            isSourcePreviewPrepared = false
            AppErrorLog.e("Preview", "VideoView error what=$what extra=$extra uri=${uri.toString().take(120)}")
            true
        }

        if (headers.isEmpty()) {
            binding.sourceVideoView.setVideoURI(uri)
        } else {
            binding.sourceVideoView.setVideoURI(uri, headers)
        }
    }

    private fun toggleSourceVideoPreview() {
        if (!isSourcePreviewPrepared) {
            toast(getString(R.string.toast_preview_still_loading))
            return
        }
        if (binding.sourceVideoView.isPlaying) {
            pauseSourceVideoPreview()
        } else {
            userWantsPreviewPlaying = true
            syncPreviewAudioVolume()
            val startSec = binding.unifiedTimeline.startSec
            val endSec = binding.unifiedTimeline.endSec
            val totalSec = max(sourceDurationSec.toFloat(), binding.unifiedTimeline.totalDurationSec)
            var playSec = binding.unifiedTimeline.playheadSec

            if (!hasUserMovedPlayhead) {
                hasUserMovedPlayhead = true
                playSec = startSec
                binding.unifiedTimeline.setPlayhead(playSec)
                updatePlayheadLabel(playSec.toDouble(), sourceDurationSec)
                previewStopsAtEndMarker = true
            } else if (playSec > endSec + 0.05f) {
                if (playSec >= totalSec - 0.08f) {
                    playSec = startSec
                    binding.unifiedTimeline.setPlayhead(playSec)
                    updatePlayheadLabel(playSec.toDouble(), sourceDurationSec)
                    previewStopsAtEndMarker = true
                } else {
                    previewStopsAtEndMarker = false
                }
            } else {
                if (playSec >= endSec - 0.05f) {
                    playSec = startSec
                    binding.unifiedTimeline.setPlayhead(playSec)
                    updatePlayheadLabel(playSec.toDouble(), sourceDurationSec)
                }
                previewStopsAtEndMarker = true
            }

            seekSourceVideoExact((playSec * 1000f).toInt())
            binding.sourceVideoView.start()
            binding.btnPreviewPlayPause.text = getString(R.string.btn_pause)
            previewHandler.removeCallbacks(previewLoopRunnable)
            previewHandler.postDelayed(previewLoopRunnable, 60L)
        }
    }

    private fun pauseSourceVideoPreview() {
        userWantsPreviewPlaying = false
        previewHandler.removeCallbacks(previewLoopRunnable)
        runCatching {
            if (binding.sourceVideoView.isPlaying) {
                binding.sourceVideoView.pause()
            }
        }
        binding.btnPreviewPlayPause.text = getString(R.string.btn_play)
    }

    private fun localizeWaStatus(st: WaConnectionState): String {
        if (st.isReady) return getString(R.string.wa_status_linked)
        if (st.needsPairing) return getString(R.string.wa_status_unlinked)
        val raw = st.statusText
        return when {
            raw.contains("Sin conexión", ignoreCase = true) -> getString(R.string.wa_status_offline)
            raw.contains("Red restaurada", ignoreCase = true) -> getString(R.string.wa_status_reconnecting)
            else -> getString(R.string.wa_status_loading_prefix) + "..."
        }
    }

    private fun renderWaStatusHeader(uiState: WaConnectionState) {
        val isLoadingState = !uiState.isReady && !uiState.needsPairing && uiState.statusText.startsWith("Cargando")
        if (isLoadingState) {
            startWaLoadingDots()
        } else {
            stopWaLoadingDots()
            binding.tvWaStatus.text = localizeWaStatus(uiState)
        }

        val pct = uiState.progress.coerceIn(0, 100)
        val showVerifyBar = !uiState.isReady && !uiState.needsPairing
        val color = ContextCompat.getColor(
            this,
            if (uiState.isReady) R.color.ivan_accent else R.color.ivan_status_pending
        )
        binding.waStatusDot.setBackgroundColor(color)
        binding.pbWaVerifying.visibility = if (showVerifyBar) View.VISIBLE else View.GONE
        binding.tvWaVerifyPercent.visibility = if (showVerifyBar) View.VISIBLE else View.GONE
        if (showVerifyBar) {
            binding.pbWaVerifying.setProgressCompat(pct, true)
            binding.tvWaVerifyPercent.text = "$pct%"
        }
        binding.btnWaReloadVerifying.visibility = if (showVerifyBar) View.VISIBLE else View.GONE
    }

    private fun observeWaState() {
        binding.sendSuccessBox.visibility = View.GONE
        val waPrefs = getSharedPreferences("wa_link_prefs", MODE_PRIVATE)
        wasPreviouslyLinked = waPrefs.getBoolean("was_linked", false)

        if (!wasPreviouslyLinked) {
            initialRevealStarted = true
            initialRevealCompleted = true
            Toast.makeText(this, getString(R.string.toast_was_not_linked), Toast.LENGTH_SHORT).show()
            applyWorkspaceVisibility(waBridge.connectionState.value)
        }

        lifecycleScope.launch {
            waBridge.connectionState.collect { st ->
                if (isUpdateRequiredBlocking) return@collect
                val pendingUnlinkCheck = !st.isReady && st.needsPairing && wasPreviouslyLinked
                val uiState = when {
                    sessionReadyInUi && !st.needsPairing ->
                        st.copy(isReady = true, statusText = "Dispositivo vinculado", progress = 100)
                    pendingUnlinkCheck ->
                        st.copy(needsPairing = false, statusText = "Cargando...", progress = max(st.progress, 90).coerceAtMost(96))
                    else -> st
                }

                renderWaStatusHeader(uiState)

                if (st.isReady) {
                    pairingConfirmJob?.cancel()
                    pairingConfirmJob = null
                    unlinkedAutoReloadTried = false
                    sessionReadyInUi = true
                    val justBecameReady = !wasPreviouslyLinked
                    wasPreviouslyLinked = true
                    waPrefs.edit().putBoolean("was_linked", true).apply()
                    if (!initialRevealStarted) {
                        initialRevealStarted = true
                        initialRevealCompleted = true
                        Toast.makeText(
                            this@MainActivity,
                            getString(R.string.toast_was_linked),
                            Toast.LENGTH_SHORT
                        ).show()
                        applyWorkspaceVisibility(st)
                        binding.tabLayout.getTabAt(0)?.select()
                    } else if (initialRevealCompleted) {
                        applyWorkspaceVisibility(st)
                        if (justBecameReady) {
                            binding.tabLayout.getTabAt(0)?.select()
                        }
                    }
                } else if (st.needsPairing) {
                    if (wasPreviouslyLinked) {
                        if (pairingConfirmJob?.isActive != true) {
                            pairingConfirmJob = lifecycleScope.launch {
                                delay(2800L)
                                val cur = waBridge.connectionState.value
                                if (cur.isReady || !cur.needsPairing) return@launch
                                if (waBridge.hadRecentLoadIssue() && !unlinkedAutoReloadTried) {
                                    unlinkedAutoReloadTried = true
                                    waBridge.reload(binding.waWebView)
                                    return@launch
                                }
                                delay(800L)
                                val confirmed = waBridge.connectionState.value
                                if (confirmed.isReady || !confirmed.needsPairing) return@launch
                                wasPreviouslyLinked = false
                                sessionReadyInUi = false
                                waPrefs.edit().putBoolean("was_linked", false).apply()
                                if (!initialRevealStarted) {
                                    initialRevealStarted = true
                                    initialRevealCompleted = true
                                    Toast.makeText(
                                        this@MainActivity,
                                        getString(R.string.toast_was_not_linked),
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                                renderWaStatusHeader(confirmed)
                                applyWorkspaceVisibility(confirmed)
                            }
                        }
                        if (initialRevealCompleted) {
                            applyWorkspaceVisibility(uiState)
                        }
                    } else {
                        waPrefs.edit().putBoolean("was_linked", false).apply()
                        if (!initialRevealStarted) {
                            initialRevealStarted = true
                            initialRevealCompleted = true
                            Toast.makeText(
                                this@MainActivity,
                                getString(R.string.toast_was_not_linked),
                                Toast.LENGTH_SHORT
                            ).show()
                            applyWorkspaceVisibility(st)
                        } else if (initialRevealCompleted) {
                            applyWorkspaceVisibility(st)
                        }
                    }
                } else {
                    pairingConfirmJob?.cancel()
                    pairingConfirmJob = null
                    if (initialRevealCompleted) {
                        applyWorkspaceVisibility(uiState)
                    }
                }
            }
        }
    }

    private fun applyWorkspaceVisibility(st: WaConnectionState) {
        if (isUpdateRequiredBlocking) {
            binding.mainContentRoot.gravity = Gravity.CENTER_VERTICAL
            binding.cardUpdateRequired.visibility = View.VISIBLE
            binding.cardWaConnection.visibility = View.GONE
            binding.pairingFormContainer.visibility = View.GONE
            binding.cardWaRequiredNotice.visibility = View.GONE
            binding.cardSource.visibility = View.GONE
            binding.cardEditor.visibility = View.GONE
            binding.cardPreview.visibility = View.GONE
            binding.cardCache.visibility = View.GONE
            binding.cardDebugLog.visibility = View.GONE
            binding.tabLayout.getTabAt(1)?.view?.visibility = View.GONE
            binding.tabLayout.requestLayout()
            if (binding.tabLayout.selectedTabPosition == 1) {
                binding.tabLayout.getTabAt(0)?.select()
            }
            return
        }

        binding.cardUpdateRequired.visibility = View.GONE
        binding.cardWaConnection.visibility = View.VISIBLE
        val effectiveReady = st.isReady || (sessionReadyInUi && !st.needsPairing)
        val showPairingUi = !effectiveReady && (st.needsPairing || !wasPreviouslyLinked)
        binding.mainContentRoot.gravity = if (effectiveReady) Gravity.TOP else Gravity.CENTER_VERTICAL
        val showConverterTab = effectiveReady && converterTabUnlocked
        binding.tabLayout.getTabAt(1)?.view?.visibility = if (showConverterTab) View.VISIBLE else View.GONE
        binding.tabLayout.requestLayout()
        binding.pairingFormContainer.visibility = if (showPairingUi) View.VISIBLE else View.GONE
        binding.btnWaReloadConnected.visibility = if (effectiveReady) View.VISIBLE else View.GONE
        binding.btnWaLogout.visibility = if (effectiveReady) View.VISIBLE else View.GONE
        binding.cardWaRequiredNotice.visibility = if (showPairingUi) View.VISIBLE else View.GONE
        binding.cardSource.visibility = if (effectiveReady) View.VISIBLE else View.GONE
        binding.cardEditor.visibility = if (effectiveReady) View.VISIBLE else View.GONE
        binding.cardCache.visibility = if (effectiveReady) View.VISIBLE else View.GONE
        binding.cardDebugLog.visibility = if (effectiveReady || (showPairingUi && AppErrorLog.errorCount.value > 0)) View.VISIBLE else View.GONE

        if (!showConverterTab && binding.tabLayout.selectedTabPosition == 1) {
            binding.tabLayout.getTabAt(0)?.select()
        }
        if (effectiveReady) {
            currentPairingCode = null
            WaLinkingService.stop(this@MainActivity)
            binding.waWebView.keepVisibleInBackground = false
            binding.pairingCodeBox.visibility = View.GONE
            binding.pairingErrorBox.visibility = View.GONE
            setFallbackVisible(false)
        } else {
            binding.cardPreview.visibility = View.GONE
        }
    }

    private fun observeDebugLog() {
        binding.sendSuccessBox.visibility = View.GONE
        lifecycleScope.launch {
            AppErrorLog.logText.collect { txt ->
                binding.tvDebugLog.text = if (txt.isBlank()) getString(R.string.debug_empty) else txt
            }
        }
        binding.sendSuccessBox.visibility = View.GONE
        lifecycleScope.launch {
            AppErrorLog.errorCount.collect { count ->
                binding.tvDebugHeader.text = getString(R.string.debug_header_fmt, count)
                val color = ContextCompat.getColor(
                    this@MainActivity,
                    if (count > 0) R.color.ivan_text_main else R.color.ivan_text_muted
                )
                binding.tvDebugHeader.setTextColor(color)
                if (count > 0 && binding.debugLogBody.visibility != View.VISIBLE) {
                    setDebugLogExpanded(true)
                }
                val st = waBridge.connectionState.value
                if (initialRevealCompleted && !st.isReady && st.needsPairing && count > 0) {
                    binding.cardDebugLog.visibility = View.VISIBLE
                }
            }
        }
    }

    private fun setDebugLogExpanded(expanded: Boolean) {
        binding.debugLogBody.visibility = if (expanded) View.VISIBLE else View.GONE
        binding.btnToggleDebugLog.text = getString(if (expanded) R.string.btn_hide else R.string.btn_view)
    }

    private fun setFallbackVisible(visible: Boolean) {
        if (visible) {
            WaLinkingService.start(this)
            binding.waWebView.keepVisibleInBackground = true
            binding.fallbackBar.visibility = View.VISIBLE
            binding.mainTabScreen.visibility = View.GONE
        } else {
            if (!waBridge.connectionState.value.isReady && currentPairingCode == null) {
                binding.waWebView.keepVisibleInBackground = false
            }
            binding.fallbackBar.visibility = View.GONE
            binding.mainTabScreen.visibility = View.VISIBLE
        }
    }

    private fun requestPairingCode() {
        val rawInput = binding.etPhoneNumber.text?.toString().orEmpty()
        val phone = CountryCodePicker.buildFullPhoneNumber(selectedCountry.dialDigits, rawInput)
        if (phone.filter { it.isDigit() }.length < 8) {
            toast(getString(R.string.toast_invalid_phone_short))
            return
        }
        hideKeyboard()
        WaLinkingService.start(this)
        binding.waWebView.keepVisibleInBackground = true
        binding.pairingErrorBox.visibility = View.GONE
        binding.btnGetPairingCode.isEnabled = false
        binding.btnGetPairingCode.text = "..."
        binding.sendSuccessBox.visibility = View.GONE
        lifecycleScope.launch {
            val res = waBridge.requestPairingCode(binding.waWebView, phone)
            binding.btnGetPairingCode.isEnabled = true
            binding.btnGetPairingCode.text = getString(R.string.btn_get_pairing_code)
            res.onSuccess { code ->
                currentPairingCode = code
                binding.pairingErrorBox.visibility = View.GONE
                binding.tvPairingCode.text = code
                binding.pairingCodeBox.visibility = View.VISIBLE
                toast(getString(R.string.toast_code_generated))
            }.onFailure { err ->
                currentPairingCode = null
                binding.waWebView.keepVisibleInBackground = false
                binding.pairingCodeBox.visibility = View.GONE
                val msg = err.message ?: getString(R.string.toast_code_failed_generic)
                AppErrorLog.e("WA", "Error generando código de vinculación", err)
                binding.tvPairingError.text = msg
                binding.pairingErrorBox.visibility = View.VISIBLE
                toast(msg)
            }
        }
    }

    private fun copyCodeAndOpenWhatsApp() {
        val code = currentPairingCode?.replace("-", "") ?: return
        WaLinkingService.start(this)
        binding.waWebView.keepVisibleInBackground = true
        val cb = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        cb.setPrimaryClip(ClipData.newPlainText("WhatsApp Code", code))
        toast(getString(R.string.toast_code_copied_open_wa, code))

        val launch = packageManager.getLaunchIntentForPackage("com.whatsapp")
            ?: packageManager.getLaunchIntentForPackage("com.whatsapp.w4b")
        if (launch != null) {
            startActivity(launch)
        } else {
            toast(getString(R.string.toast_wa_not_installed))
        }
    }

    private fun handleShareIntent(intent: Intent?) {
        if (intent == null || intent.action != Intent.ACTION_SEND) return
        if (!waBridge.connectionState.value.isReady) {
            toast(getString(R.string.toast_link_wa_before_share))
            return
        }
        val type = intent.type ?: return

        if (type == "text/plain") {
            val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)
            val url = MediaSourceManager.extractUrl(sharedText)
            if (url != null) {
                binding.etUrl.setText(url)
                probeRemoteUrl(url)
            }
            return
        }

        val streamUri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_STREAM)
        } ?: return

        if (type.startsWith("audio/")) {
            onAudioUriSelected(streamUri)
        } else {
            onVisualUriSelected(streamUri)
        }
    }

    private fun decodeSampledPreviewBitmap(file: File, maxDim: Int = 1024): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > maxDim * 2 || bounds.outHeight / sample > maxDim * 2) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeFile(file.absolutePath, opts)
    }

    private fun setupStillImagePreview(bitmap: Bitmap?, width: Int, height: Int) {
        pauseSourceVideoPreview()
        isSourcePreviewPrepared = false
        previewMpRef = null
        sourceVisualWidth = width
        sourceVisualHeight = height
        binding.sourceVideoContainer.visibility = View.VISIBLE
        binding.pbVideoLoading.visibility = View.GONE
        binding.sourceVideoView.visibility = View.GONE
        binding.videoTimelineControls.visibility = View.GONE
        binding.sourceImageView.visibility = View.VISIBLE
        binding.sourceImageView.setImageBitmap(bitmap)
        if (width > 0 && height > 0) {
            binding.cropOverlay.setVideoAspect(width, height, resetBox = true)
        }
        binding.editorSectionToggle.check(R.id.btnTabCrop)
    }

    private fun applyStillImageAudioDefaults(isStillImage: Boolean) {
        if (isStillImage) {
            if (localAudioUri == null && !binding.swMuteAudio.isChecked) {
                binding.swMuteAudio.isChecked = true
                autoMutedForStillImage = true
            }
        } else if (autoMutedForStillImage) {
            autoMutedForStillImage = false
            if (localAudioUri == null && !binding.swMuteVideoOriginal.isChecked) {
                binding.swMuteAudio.isChecked = false
            }
        }
    }

    private fun onVisualUriSelected(uri: Uri) {
        stopSourceVideoBeforePurge()
        TempWorkDir.purgePreview(this)
        remoteInfo = null
        localVisualUri = uri
        activeConverterUrl = null
        setConverterTabUnlocked(false)
        binding.etUrl.setText("")

        binding.sendSuccessBox.visibility = View.GONE
        lifecycleScope.launch {
            val (info, previewBmp) = withContext(Dispatchers.IO) {
                TempWorkDir.withTempDir(this@MainActivity) { dir ->
                    val localInfo = MediaSourceManager.copyUriToWorkDir(this@MainActivity, uri, dir, "probe")
                    val bmp = if (localInfo.kind == LocalKind.IMAGE) {
                        decodeSampledPreviewBitmap(localInfo.file)
                    } else null
                    localInfo to bmp
                }
            }
            refreshCacheInfo()
            localVisualIsStillImage = info.kind == LocalKind.IMAGE
            binding.swStillMode.isChecked = localVisualIsStillImage
            applyStillImageAudioDefaults(localVisualIsStillImage)

            if (!localVisualIsStillImage) {
                setupSourceVideoPreview(uri, emptyMap(), info.durationSec)
            } else {
                setupStillImagePreview(previewBmp, info.width, info.height)
            }
            setEditorUnlocked(true, expandOnUnlock = true)
            setEditorExpanded(true)

            binding.tvSourceSummary.text = buildString {
                append(getString(R.string.local_file_prefix, info.displayName))
                if (info.durationSec > 0) append(" (${String.format(Locale.US, "%.1f", info.durationSec)}s)")
                if (info.width > 0) append(" • ${info.width}×${info.height}")
            }
        }
    }

    private fun onAudioUriSelected(uri: Uri) {
        localAudioUri = uri
        autoMutedForStillImage = false
        binding.extraAudioRow.visibility = View.VISIBLE
        binding.swMuteAudio.isChecked = false
        binding.swMuteVideoOriginal.isChecked = true
        syncPreviewAudioVolume()
        toast(getString(R.string.toast_external_audio_selected))
    }

    private fun syncPreviewAudioVolume(mp: MediaPlayer? = previewMpRef) {
        val muted = binding.swMuteAudio.isChecked || binding.swMuteVideoOriginal.isChecked
        val vol = if (muted) 0f else 1f
        runCatching { mp?.setVolume(vol, vol) }
    }

    private fun probeRemoteUrl(url: String) {
        if (isBusy) return

        // Detección inmediata de plataforma: Instagram abre directo la pestaña Convertidor (SSSInsta)
        if (MediaSourceManager.isInstagramUrl(url)) {
            openConverterTabForUrl(url = url)
            toast(getString(R.string.toast_instagram_detected))
            return
        }

        binding.sendSuccessBox.visibility = View.GONE
        lifecycleScope.launch {
            stopSourceVideoBeforePurge()
            TempWorkDir.purgePreview(this@MainActivity)
            setInputsEnabled(false)
            isBusy = true
            setAnalyzeProgress(true, 5, getString(R.string.status_connecting))
            try {
                waitForEngines()
                val info = MediaSourceManager.probeRemoteUrl(
                    context = this@MainActivity,
                    rawUrl = url,
                    snifferWebView = binding.snifferWebView
                ) { pct, msg ->
                    setAnalyzeProgress(true, pct, msg)
                }
                remoteInfo = info
                localVisualUri = null
                localVisualIsStillImage = false
                binding.swStillMode.isChecked = info.isStillImage
                applyStillImageAudioDefaults(info.isStillImage)
                activeConverterUrl = null
                setConverterTabUnlocked(false)

                when {
                    info.isStillImage && info.localPreviewFile != null && info.localPreviewFile.exists() -> {
                        val (bmp, bounds) = withContext(Dispatchers.IO) {
                            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                            BitmapFactory.decodeFile(info.localPreviewFile.absolutePath, opts)
                            decodeSampledPreviewBitmap(info.localPreviewFile) to opts
                        }
                        setupStillImagePreview(bmp, bounds.outWidth, bounds.outHeight)
                    }
                    info.localPreviewFile != null && info.localPreviewFile.exists() -> {
                        setupSourceVideoPreview(
                            Uri.fromFile(info.localPreviewFile),
                            emptyMap(),
                            info.durationSec
                        )
                    }
                    !info.previewStreamUrl.isNullOrBlank() -> {
                        setupSourceVideoPreview(
                            Uri.parse(info.previewStreamUrl),
                            info.previewHeaders,
                            info.durationSec
                        )
                    }
                    else -> {
                        pauseSourceVideoPreview()
                        binding.sourceVideoContainer.visibility = View.GONE
                        val suggestedDur = if (info.durationSec > 0) info.durationSec.coerceIn(1.0, 6.0) else 6.0
                        binding.etStartSec.setText("0")
                        binding.etDurationSec.setText(String.format(Locale.US, "%.1f", suggestedDur))
                    }
                }

                binding.tvSourceSummary.text = buildString {
                    append("[${info.extractor}] ${info.title}")
                    if (info.durationSec > 0) {
                        append(getString(R.string.duration_suffix, String.format(Locale.US, "%.1f", info.durationSec)))
                    }
                }
                setEditorUnlocked(true, expandOnUnlock = true)
                setEditorExpanded(true)
            } catch (e: Throwable) {
                if (MediaSourceManager.isFacebookUrl(url) || MediaSourceManager.isTikTokUrl(url)) {
                    AppErrorLog.i("Analyze", "Fallo extracción directa ($url): ${e.message}. Abriendo convertidor.")
                    openConverterTabForUrl(url = url)
                    toast(getString(R.string.toast_opening_converter))
                } else {
                    AppErrorLog.e("Analyze", "Error analizando link ($url)", e)
                    toast(e.message ?: getString(R.string.toast_probe_error))
                }
            } finally {
                refreshCacheInfo()
                isBusy = false
                setInputsEnabled(true)
                setAnalyzeProgress(false, 0, "")
            }
        }
    }

    private fun generateSticker() {
        if (isBusy) return
        val typedUrl = MediaSourceManager.extractUrl(binding.etUrl.text?.toString())
        val hasLocalVisual = localVisualUri != null
        if (!hasLocalVisual && typedUrl == null) {
            toast(getString(R.string.toast_need_source))
            return
        }

        pauseSourceVideoPreview()
        val startSec = (binding.etStartSec.text?.toString()?.toDoubleOrNull() ?: 0.0).coerceAtLeast(0.0)
        val durSec = (binding.etDurationSec.text?.toString()?.toDoubleOrNull() ?: 6.0).coerceIn(0.5, 60.0)
        val fitMode = if (binding.toggleFitMode.checkedButtonId == R.id.btnFitCrop) {
            FitMode.RECORTAR
        } else {
            FitMode.AJUSTAR
        }
        val matchedRemote = remoteInfo?.takeIf {
            typedUrl != null && MediaSourceManager.normalizeUrl(typedUrl) == it.url
        }
        val sourceIsStillImage = (localVisualUri != null && localVisualIsStillImage) ||
            (localVisualUri == null && matchedRemote?.isStillImage == true)
        val stillMode = binding.swStillMode.isChecked || sourceIsStillImage
        val muteVideoOriginal = binding.swMuteVideoOriginal.isChecked
        val muteFullSticker = binding.swMuteAudio.isChecked
        val muteAudio = muteFullSticker || (sourceIsStillImage && localAudioUri == null)
        if (muteVideoOriginal && !muteAudio && localAudioUri == null) {
            toast(getString(R.string.toast_muted_need_audio))
            return
        }
        val cropRect = if (fitMode == FitMode.RECORTAR) binding.cropOverlay.getNormalizedCropRect() else null
        val packName = binding.etPackName.text?.toString().orEmpty()
        val publisher = binding.etPublisher.text?.toString().orEmpty()
        val autoSend = binding.swAutoSend.isChecked && waBridge.connectionState.value.isReady

        binding.sendSuccessBox.visibility = View.GONE
        lifecycleScope.launch {
            isBusy = true
            setInputsEnabled(false)
            setCreateProgress(true, 4, getString(R.string.status_preparing_engines))
            stopPreviewAudio()
            try {
                waitForEngines()

                val result = TempWorkDir.withTempDir(this@MainActivity) { workDir ->
                    var visualFile: File
                    var visualAlreadyTrimmed = false

                    if (localVisualUri != null) {
                        setCreateProgress(true, 30, getString(R.string.status_reading_local))
                        visualFile = withContext(Dispatchers.IO) {
                            MediaSourceManager.copyUriToWorkDir(
                                this@MainActivity,
                                localVisualUri!!,
                                workDir,
                                "visual"
                            ).file
                        }
                    } else {
                        val url = typedUrl!!
                        setCreateProgress(true, 10, getString(R.string.status_downloading_clip))
                        val (downloaded, partial) = MediaSourceManager.downloadForSticker(
                            context = this@MainActivity,
                            rawUrl = url,
                            startSec = startSec,
                            endSec = startSec + durSec,
                            workDir = workDir,
                            processId = "st_${System.currentTimeMillis()}",
                            existingPreviewFile = matchedRemote?.localPreviewFile
                        ) { pct, _ ->
                            val scaled = (10 + (pct * 0.45f)).toInt().coerceIn(10, 55)
                            setCreateProgress(true, scaled, getString(R.string.status_downloading_clip))
                        }
                        visualFile = downloaded
                        visualAlreadyTrimmed = partial
                    }

                    val audioFile: File = if (localAudioUri != null) {
                        setCreateProgress(true, 58, getString(R.string.status_preparing_extra_audio))
                        withContext(Dispatchers.IO) {
                            MediaSourceManager.copyUriToWorkDir(
                                this@MainActivity,
                                localAudioUri!!,
                                workDir,
                                "audio"
                            ).file
                        }
                    } else {
                        visualFile
                    }

                    val audioStart = if (audioFile == visualFile) startSec else 0.0
                    withContext(Dispatchers.IO) {
                        StickerConverter.convertToSoundSticker(
                            context = this@MainActivity,
                            visualFile = visualFile,
                            audioFile = audioFile,
                            workDir = workDir,
                            startSec = startSec,
                            durationSec = durSec,
                            audioStartSec = audioStart,
                            isStillImage = stillMode,
                            fitMode = fitMode,
                            cropRect = cropRect,
                            muteAudio = muteAudio,
                            packName = packName,
                            publisher = publisher,
                            visualAlreadyTrimmed = visualAlreadyTrimmed,
                            onStatus = { msg ->
                                val pct = when {
                                    msg.contains("audio", ignoreCase = true) || msg.contains("Opus", ignoreCase = true) -> 65
                                    msg.contains("fijo", ignoreCase = true) || msg.contains("WebP", ignoreCase = true) -> 80
                                    msg.contains("512") -> 75
                                    msg.contains("384") -> 80
                                    msg.contains("320") -> 84
                                    else -> 88
                                }
                                setCreateProgress(true, pct, msg)
                            }
                        )
                    }
                }

                currentSticker = result
                showStickerPreview(result)

                if (autoSend) {
                    setCreateProgress(true, 94, getString(R.string.status_sending_wa))
                    val sendRes = waBridge.publishSticker(binding.waWebView, result, "propio") { prog ->
                        setCreateProgress(true, 97, prog)
                    }
                    sendRes.onSuccess { msg ->
                        binding.sendSuccessBox.visibility = View.VISIBLE
                        setCreateProgress(true, 100, msg)
                    }.onFailure { err ->
                        handlePublishFailure(err, getString(R.string.err_sticker_sent_fail))
                    }
                } else {
                    setCreateProgress(true, 100, getString(R.string.status_sticker_ready_saved))
                    toast(getString(if (muteAudio) R.string.toast_silent_sticker_ready else R.string.toast_sound_sticker_ready))
                }
            } catch (e: Throwable) {
                AppErrorLog.e("Sticker", "Error creando sticker", e)
                toast(getString(R.string.toast_generic_error, e.message.orEmpty()))
            } finally {
                refreshCacheInfo()
                isBusy = false
                setInputsEnabled(true)
                delay(700)
                setCreateProgress(false, 0, "")
            }
        }
    }

    private fun restartStickerAnimation(sticker: StickerResult) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching {
                val source = ImageDecoder.createSource(ByteBuffer.wrap(sticker.webpBytes))
                val drawable = ImageDecoder.decodeDrawable(source)
                binding.ivStickerPreview.setImageDrawable(drawable)
                if (drawable is AnimatedImageDrawable) {
                    drawable.repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
                    drawable.start()
                }
            }
        } else {
            val bmp = BitmapFactory.decodeByteArray(sticker.webpBytes, 0, sticker.webpBytes.size)
            binding.ivStickerPreview.setImageBitmap(bmp)
        }
    }

    private fun showStickerPreview(sticker: StickerResult) {
        binding.cardPreview.visibility = View.VISIBLE
        binding.sendSuccessBox.visibility = View.GONE
        restartStickerAnimation(sticker)

        val webpKb = sticker.webpBytes.size / 1024
        val fpsTxt = sticker.fps?.let { " • $it fps" } ?: getString(R.string.specs_fixed_tag)
        binding.btnPlayAudio.visibility = if (sticker.hasSound || sticker.isAnimated) View.VISIBLE else View.GONE
        if (sticker.hasSound) {
            val oggKb = sticker.oggBytes.size / 1024
            binding.tvStickerSpecs.text = getString(
                R.string.specs_with_audio,
                sticker.side,
                sticker.side,
                fpsTxt,
                webpKb,
                oggKb,
                sticker.secondsAudio
            )
        } else {
            binding.tvStickerSpecs.text = getString(
                R.string.specs_silent,
                sticker.side,
                sticker.side,
                fpsTxt,
                webpKb
            )
        }
    }

    private fun playStickerAudioPreview() {
        val sticker = currentSticker ?: return
        stopPreviewAudio()
        if (!sticker.hasSound) {
            restartStickerAnimation(sticker)
            return
        }
        val tempAudio = File(cacheDir, "preview_sound.ogg")
        try {
            tempAudio.writeBytes(sticker.oggBytes)
            val mp = MediaPlayer().apply {
                setDataSource(tempAudio.absolutePath)
                setOnCompletionListener {
                    tempAudio.delete()
                    stopPreviewAudio()
                }
                setOnErrorListener { _, _, _ ->
                    tempAudio.delete()
                    stopPreviewAudio()
                    true
                }
                prepare()
            }
            mediaPlayer = mp
            restartStickerAnimation(sticker)
            mp.start()
        } catch (e: Throwable) {
            tempAudio.delete()
            AppErrorLog.e("Audio", "Error reproduciendo audio del sticker", e)
            toast(getString(R.string.toast_audio_play_err, e.message.orEmpty()))
        }
    }

    private fun stopStickerPlayback() {
        stopPreviewAudio()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            (binding.ivStickerPreview.drawable as? AnimatedImageDrawable)?.stop()
        }
    }

    private fun stopPreviewAudio() {
        runCatching {
            mediaPlayer?.stop()
            mediaPlayer?.release()
        }
        mediaPlayer = null
        File(cacheDir, "preview_sound.ogg").delete()
    }

    private fun sendCurrentSticker() {
        val sticker = currentSticker ?: run {
            toast(getString(R.string.toast_create_sticker_first))
            return
        }
        if (!waBridge.connectionState.value.isReady) {
            toast(getString(R.string.toast_link_number_first))
            return
        }
        if (isBusy) return

        binding.sendSuccessBox.visibility = View.GONE
        lifecycleScope.launch {
            isBusy = true
            setInputsEnabled(false)
            setCreateProgress(true, 30, getString(R.string.status_sending_wa))
            val res = waBridge.publishSticker(binding.waWebView, sticker, "propio") { prog ->
                val pct = when {
                    prog.contains("audio", ignoreCase = true) -> 55
                    prog.contains("sticker", ignoreCase = true) -> 80
                    prog.contains("Confirmando", ignoreCase = true) -> 92
                    else -> 40
                }
                setCreateProgress(true, pct, prog)
            }
            isBusy = false
            setInputsEnabled(true)
            setCreateProgress(false, 0, "")
            res.onSuccess { msg ->
                refreshCacheInfo()
                binding.sendSuccessBox.visibility = View.VISIBLE
            }.onFailure { err ->
                handlePublishFailure(err, getString(R.string.err_sending_prefix))
            }
        }
    }

    private fun handlePublishFailure(err: Throwable, prefix: String) {
        AppErrorLog.e("StickerSend", prefix, err)
        val msg = err.message.orEmpty()
        val isInternalWaSyncErr = msg.contains("Minified invariant", ignoreCase = true) ||
            msg.contains("WorkerGlobalScope", ignoreCase = true) ||
            msg.contains("importScripts", ignoreCase = true)
        if (isInternalWaSyncErr) {
            waBridge.reload(binding.waWebView)
            toast(getString(R.string.toast_wa_internal_reload))
        } else {
            toast("$prefix: $msg")
        }
    }

    private fun updateExtractor() {
        if (isBusy) return
        binding.sendSuccessBox.visibility = View.GONE
        lifecycleScope.launch {
            isBusy = true
            setInputsEnabled(false)
            setAnalyzeProgress(true, 45, getString(R.string.status_updating_extractor))
            try {
                waitForEngines()
                val status = withContext(Dispatchers.IO) {
                    MediaSourceManager.updateYtDlp(this@MainActivity)
                }
                setAnalyzeProgress(true, 100, getString(R.string.status_update_done))
                val msg = when (status) {
                    YoutubeDL.UpdateStatus.DONE -> getString(R.string.toast_engine_updated)
                    YoutubeDL.UpdateStatus.ALREADY_UP_TO_DATE -> getString(R.string.toast_engine_already_updated)
                    else -> getString(R.string.toast_engine_update_status, status.toString())
                }
                toast(msg)
            } catch (e: Throwable) {
                AppErrorLog.e("Updater", "Error actualizando motor yt-dlp", e)
                toast(getString(R.string.toast_engine_update_err, e.message.orEmpty()))
            } finally {
                isBusy = false
                setInputsEnabled(true)
                setAnalyzeProgress(false, 0, "")
            }
        }
    }

    private suspend fun waitForEngines() {
        val app = application as StickerApp
        var waited = 0
        while (!app.enginesReady && app.initError == null && waited < 30_000) {
            delay(250)
            waited += 250
        }
        app.initError?.let { throw IllegalStateException(getString(R.string.err_engines_init_failed, it)) }
        if (!app.enginesReady) throw IllegalStateException(getString(R.string.err_engines_timeout))
    }

    private fun setInputsEnabled(enabled: Boolean) {
        binding.btnGenerate.isEnabled = enabled
        binding.btnProbeUrl.isEnabled = enabled
        binding.btnSendSelf.isEnabled = enabled
    }

    private fun setAnalyzeProgress(visible: Boolean, percent: Int, message: String) {
        runOnUiThread {
            binding.analyzeProgressContainer.visibility = if (visible) View.VISIBLE else View.GONE
            if (visible) {
                val p = percent.coerceIn(0, 100)
                binding.pbAnalyze.setProgressCompat(p, true)
                binding.tvAnalyzeStatus.text = message
                binding.tvAnalyzePercent.text = "$p%"
            }
        }
    }

    private fun setCreateProgress(visible: Boolean, percent: Int, message: String) {
        runOnUiThread {
            binding.createProgressContainer.visibility = if (visible) View.VISIBLE else View.GONE
            if (visible) {
                val p = percent.coerceIn(0, 100)
                binding.pbCreate.setProgressCompat(p, true)
                binding.tvProcessStatus.text = message
                binding.tvCreatePercent.text = "$p%"
            }
        }
    }

    private fun setConverterTabUnlocked(unlocked: Boolean) {
        converterTabUnlocked = unlocked
        val canShow = unlocked && !isUpdateRequiredBlocking && waBridge.connectionState.value.isReady
        binding.tabLayout.getTabAt(1)?.view?.visibility = if (canShow) View.VISIBLE else View.GONE
        binding.tabLayout.requestLayout()
        if (!canShow && binding.tabLayout.selectedTabPosition == 1) {
            binding.tabLayout.getTabAt(0)?.select()
        }
    }

    private fun setSourceExpanded(expanded: Boolean) {
        binding.sourceCardBody.visibility = if (expanded) View.VISIBLE else View.GONE
        binding.btnToggleSourceCard.text = getString(if (expanded) R.string.btn_hide else R.string.btn_open)
    }

    private fun setEditorUnlocked(unlocked: Boolean, expandOnUnlock: Boolean = false) {
        val wasUnlocked = editorUnlocked
        editorUnlocked = unlocked
        binding.cardEditor.alpha = if (unlocked) 1f else 0.52f
        binding.btnToggleEditorCard.isEnabled = unlocked
        binding.btnToggleEditorCard.alpha = if (unlocked) 1f else 0.35f
        if (!unlocked) {
            setEditorExpanded(false)
        } else if (!wasUnlocked && expandOnUnlock) {
            setEditorExpanded(true)
        }
    }

    private fun setEditorExpanded(expanded: Boolean) {
        val effectiveExpanded = expanded && editorUnlocked
        binding.editorCardBody.visibility = if (effectiveExpanded) View.VISIBLE else View.GONE
        binding.btnToggleEditorCard.text = getString(if (effectiveExpanded) R.string.btn_hide else R.string.btn_open)
        val hasSource = remoteInfo != null || localVisualUri != null ||
            MediaSourceManager.extractUrl(binding.etUrl.text?.toString()) != null
        binding.tvEditorCollapsedHint.visibility = if (effectiveExpanded) View.GONE else View.VISIBLE
        binding.tvEditorCollapsedHint.text = getString(
            if (hasSource) R.string.step2_collapsed_ready else R.string.step2_collapsed_empty
        )
    }

    private fun checkRequiredUpdateOnStartup() {
        if (updateCheckStarted) return
        updateCheckStarted = true

        lifecycleScope.launch {
            val res = AppUpdater.checkLatestRelease(BuildConfig.VERSION_NAME)
            if (res is UpdateCheckResult.Available) {
                requiredUpdateRelease = res.release
                isUpdateRequiredBlocking = true
                stopWaLoadingDots()
                WaLinkingService.stop(this@MainActivity)
                binding.waWebView.keepVisibleInBackground = false
                binding.waWebView.onPause()
                binding.waWebView.pauseTimers()
                setFallbackVisible(false)

                binding.tvUpdateRequiredVersion.text = getString(R.string.update_new_version, res.release.versionName)
                binding.tvUpdateRequiredVersion.visibility = View.VISIBLE
                binding.pbUpdateDownload.visibility = View.GONE
                binding.tvUpdateProgress.visibility = View.GONE
                binding.btnUpdateAppNow.isEnabled = true
                binding.btnUpdateAppNow.text = getString(R.string.btn_update_app)
                applyWorkspaceVisibility(waBridge.connectionState.value)
            } else if (res is UpdateCheckResult.Error) {
                AppErrorLog.i("AppUpdate", "Check silencioso omitido: ${res.message}")
            }
        }
    }

    private fun startInAppUpdateDownload(rel: AppReleaseInfo) {
        if (isDownloadingUpdate) return
        isDownloadingUpdate = true
        binding.btnUpdateAppNow.isEnabled = false
        binding.pbUpdateDownload.visibility = View.VISIBLE
        binding.tvUpdateProgress.visibility = View.VISIBLE
        binding.pbUpdateDownload.setProgressCompat(0, false)
        binding.tvUpdateProgress.text = getString(R.string.update_downloading_pct, 0)

        lifecycleScope.launch {
            try {
                val apkFile = AppUpdater.downloadReleaseApk(this@MainActivity, rel) { pct ->
                    runOnUiThread {
                        binding.pbUpdateDownload.setProgressCompat(pct, true)
                        binding.tvUpdateProgress.text = getString(R.string.update_downloading_pct, pct)
                    }
                }
                downloadedUpdateApk = apkFile
                binding.pbUpdateDownload.setProgressCompat(100, true)
                binding.tvUpdateProgress.text = getString(R.string.update_ready_install)
                binding.btnUpdateAppNow.isEnabled = true
                binding.btnUpdateAppNow.text = getString(R.string.btn_install_update)
                installDownloadedUpdate(apkFile)
            } catch (err: Throwable) {
                AppErrorLog.e("AppUpdate", "Fallo descarga interna de actualización", err)
                binding.pbUpdateDownload.visibility = View.GONE
                binding.tvUpdateProgress.visibility = View.GONE
                binding.btnUpdateAppNow.isEnabled = true
                binding.btnUpdateAppNow.text = getString(R.string.btn_update_app)
                toast(getString(R.string.toast_update_download_err, err.message.orEmpty()))
            } finally {
                isDownloadingUpdate = false
            }
        }
    }

    private fun installDownloadedUpdate(apkFile: File) {
        if (!packageManager.canRequestPackageInstalls()) {
            waitingUnknownSourcesPermission = true
            toast(getString(R.string.toast_allow_unknown_install))
            runCatching {
                val settingsIntent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:$packageName")
                )
                startActivity(settingsIntent)
            }.onFailure { err ->
                waitingUnknownSourcesPermission = false
                toast(getString(R.string.toast_update_download_err, err.message.orEmpty()))
            }
            return
        }
        runCatching {
            AppUpdater.launchApkInstaller(this, apkFile)
        }.onFailure { err ->
            toast(getString(R.string.toast_update_download_err, err.message.orEmpty()))
        }
    }

    private fun refreshCacheInfo() {
        val kb = TempWorkDir.cacheBytes(this) / 1024
        binding.tvCacheInfo.text = getString(R.string.cache_info_fmt, kb)
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
    }
}
