package com.fogvisor.app

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.net.Uri
import android.opengl.GLSurfaceView
import android.os.Build
import android.os.Bundle
import android.os.CountDownTimer
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.Surface
import android.view.View
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceOrientedMeteringPointFactory
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.atan2

class MainActivity : AppCompatActivity(), SensorEventListener {

    enum class CameraMode { PHOTO, FOG_VISION, NIGHT_FOG, VIDEO, PRO }

    private lateinit var glView: GLSurfaceView
    private lateinit var renderer: FogRenderer

    // UI Panels & Overlays
    private lateinit var quickControlsPanel: LinearLayout
    private lateinit var proControlsPanel: LinearLayout
    private lateinit var gridOverlay: View
    private lateinit var levelerLine: View
    private lateinit var focusRing: View
    private lateinit var flashOverlay: View
    private lateinit var tvCountdown: TextView
    private lateinit var tvRecordingTimer: TextView
    private lateinit var tvStatusBadge: TextView
    private lateinit var ivGalleryThumb: ImageView
    private lateinit var btnShutter: View

    // Top / Quick controls
    private lateinit var btnFlash: ImageButton
    private lateinit var btnTimer: TextView
    private lateinit var btnAspectRatio: TextView
    private lateinit var btnQuickControls: ImageButton
    private lateinit var btnSplitToggle: TextView
    private lateinit var btnGridToggle: TextView
    private lateinit var btnLevelToggle: TextView

    // FogVision Sliders
    private lateinit var seekDehaze: SeekBar
    private lateinit var seekBoost: SeekBar
    private lateinit var seekExposure: SeekBar
    private lateinit var tvDehazeVal: TextView
    private lateinit var tvBoostVal: TextView
    private lateinit var tvEvVal: TextView

    // Pro Hardware Sliders
    private lateinit var seekIso: SeekBar
    private lateinit var seekShutterSpeed: SeekBar
    private lateinit var seekFocus: SeekBar
    private lateinit var tvIsoVal: TextView
    private lateinit var tvShutterVal: TextView
    private lateinit var tvFocusVal: TextView
    private lateinit var btnProAuto: TextView

    private lateinit var zoomButtons: List<Pair<TextView, Float>>
    private lateinit var modeButtons: List<Pair<TextView, CameraMode>>

    private val cameraExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var activeRecording: Recording? = null

    private var currentMode = CameraMode.FOG_VISION
    private var lensFacing = CameraSelector.LENS_FACING_BACK
    private var flashMode = ImageCapture.FLASH_MODE_OFF // OFF -> AUTO -> ON
    private var timerSeconds = 0 // 0 -> 2 -> 5 -> 10
    private var aspectRatioIndex = 0 // 0 = 3:4 (12MP), 1 = 9:16, 2 = FULL
    private var currentZoom = 1.0f
    private var lastSavedUri: Uri? = null
    private var levelerEnabled = true

    // Pro hardware ranges
    private var isoMin = 50
    private var isoMax = 3200
    private var minFocusDist = 10f
    private var proManualActive = false

    private var sensorManager: SensorManager? = null
    private var accelerometer: Sensor? = null
    private lateinit var scaleGestureDetector: ScaleGestureDetector

    private val requestPermissionsLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        if (results[Manifest.permission.CAMERA] == true) {
            startCamera()
        } else {
            Toast.makeText(this, "Camera permission is required", Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableImmersiveMode()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_main)

        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        accelerometer = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

        bindViews()
        setupRenderer()
        setupControls()
        setupGestures()
        switchMode(CameraMode.FOG_VISION, rebind = false)
    }

    private fun enableImmersiveMode() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.hide(WindowInsetsCompat.Type.statusBars())
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    private fun bindViews() {
        glView = findViewById(R.id.glSurfaceView)
        quickControlsPanel = findViewById(R.id.quickControlsPanel)
        proControlsPanel = findViewById(R.id.proControlsPanel)
        gridOverlay = findViewById(R.id.gridOverlay)
        levelerLine = findViewById(R.id.levelerLine)
        focusRing = findViewById(R.id.focusRing)
        flashOverlay = findViewById(R.id.flashOverlay)
        tvCountdown = findViewById(R.id.tvCountdown)
        tvRecordingTimer = findViewById(R.id.tvRecordingTimer)
        tvStatusBadge = findViewById(R.id.tvStatusBadge)
        ivGalleryThumb = findViewById(R.id.ivGalleryThumb)
        btnShutter = findViewById(R.id.btnShutter)

        btnFlash = findViewById(R.id.btnFlash)
        btnTimer = findViewById(R.id.btnTimer)
        btnAspectRatio = findViewById(R.id.btnAspectRatio)
        btnQuickControls = findViewById(R.id.btnQuickControls)
        btnSplitToggle = findViewById(R.id.btnSplitToggle)
        btnGridToggle = findViewById(R.id.btnGridToggle)
        btnLevelToggle = findViewById(R.id.btnLevelToggle)

        seekDehaze = findViewById(R.id.seekDehaze)
        seekBoost = findViewById(R.id.seekBoost)
        seekExposure = findViewById(R.id.seekExposure)
        tvDehazeVal = findViewById(R.id.tvDehazeVal)
        tvBoostVal = findViewById(R.id.tvBoostVal)
        tvEvVal = findViewById(R.id.tvEvVal)

        seekIso = findViewById(R.id.seekIso)
        seekShutterSpeed = findViewById(R.id.seekShutterSpeed)
        seekFocus = findViewById(R.id.seekFocus)
        tvIsoVal = findViewById(R.id.tvIsoVal)
        tvShutterVal = findViewById(R.id.tvShutterVal)
        tvFocusVal = findViewById(R.id.tvFocusVal)
        btnProAuto = findViewById(R.id.btnProAuto)

        zoomButtons = listOf(
            findViewById<TextView>(R.id.btnZoom06) to 0.6f,
            findViewById<TextView>(R.id.btnZoom1) to 1.0f,
            findViewById<TextView>(R.id.btnZoom2) to 2.0f,
            findViewById<TextView>(R.id.btnZoom3) to 3.0f,
            findViewById<TextView>(R.id.btnZoom5) to 5.0f,
            findViewById<TextView>(R.id.btnZoom10) to 10.0f
        )

        modeButtons = listOf(
            findViewById<TextView>(R.id.modePhoto) to CameraMode.PHOTO,
            findViewById<TextView>(R.id.modeFog) to CameraMode.FOG_VISION,
            findViewById<TextView>(R.id.modeNightFog) to CameraMode.NIGHT_FOG,
            findViewById<TextView>(R.id.modeVideo) to CameraMode.VIDEO,
            findViewById<TextView>(R.id.modePro) to CameraMode.PRO
        )
    }

    private fun setupRenderer() {
        glView.setEGLContextClientVersion(3)
        renderer = FogRenderer(
            onSurfaceTextureReady = {
                runOnUiThread { checkPermissionsAndStart() }
            },
            requestRender = { glView.requestRender() }
        )
        glView.setRenderer(renderer)
        glView.renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
    }

    private fun setupControls() {
        // Flash cycle: OFF -> AUTO -> ON
        btnFlash.setOnClickListener {
            flashMode = when (flashMode) {
                ImageCapture.FLASH_MODE_OFF -> ImageCapture.FLASH_MODE_AUTO
                ImageCapture.FLASH_MODE_AUTO -> ImageCapture.FLASH_MODE_ON
                else -> ImageCapture.FLASH_MODE_OFF
            }
            imageCapture?.flashMode = flashMode
            if (currentMode == CameraMode.VIDEO) {
                camera?.cameraControl?.enableTorch(flashMode == ImageCapture.FLASH_MODE_ON)
            }
            btnFlash.setImageResource(
                when (flashMode) {
                    ImageCapture.FLASH_MODE_ON -> R.drawable.ic_flash_on
                    ImageCapture.FLASH_MODE_AUTO -> R.drawable.ic_flash_auto
                    else -> R.drawable.ic_flash_off
                }
            )
            val label = when (flashMode) {
                ImageCapture.FLASH_MODE_ON -> "Flash ON"
                ImageCapture.FLASH_MODE_AUTO -> "Flash AUTO"
                else -> "Flash OFF"
            }
            Toast.makeText(this, label, Toast.LENGTH_SHORT).show()
        }

        // Timer cycle: OFF -> 2s -> 5s -> 10s
        btnTimer.setOnClickListener {
            timerSeconds = when (timerSeconds) {
                0 -> 2
                2 -> 5
                5 -> 10
                else -> 0
            }
            btnTimer.text = if (timerSeconds == 0) "OFF" else "${timerSeconds}s"
            btnTimer.setTextColor(
                ContextCompat.getColor(
                    this,
                    if (timerSeconds > 0) R.color.oneui_yellow else R.color.white
                )
            )
        }

        // Aspect Ratio cycle: 3:4 (12MP) -> 9:16 -> FULL
        btnAspectRatio.setOnClickListener {
            aspectRatioIndex = (aspectRatioIndex + 1) % 3
            btnAspectRatio.text = when (aspectRatioIndex) {
                0 -> "3:4"
                1 -> "9:16"
                else -> "FULL"
            }
            renderer.fitInsideViewport = (aspectRatioIndex == 0)
            startCamera()
        }

        // One UI 9.5 Quick Controls Drawer Toggle
        btnQuickControls.setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            val show = quickControlsPanel.visibility != View.VISIBLE
            quickControlsPanel.visibility = if (show) View.VISIBLE else View.GONE
            if (show) proControlsPanel.visibility = View.GONE
        }

        // Quick Toggles
        btnSplitToggle.setOnClickListener {
            renderer.splitScreen = !renderer.splitScreen
            btnSplitToggle.setTextColor(
                ContextCompat.getColor(
                    this,
                    if (renderer.splitScreen) R.color.oneui_yellow else R.color.white
                )
            )
            updateStatusBadge()
        }

        btnGridToggle.setOnClickListener {
            val show = gridOverlay.visibility != View.VISIBLE
            gridOverlay.visibility = if (show) View.VISIBLE else View.GONE
            btnGridToggle.setTextColor(
                ContextCompat.getColor(this, if (show) R.color.oneui_yellow else R.color.white)
            )
        }

        btnLevelToggle.setOnClickListener {
            levelerEnabled = !levelerEnabled
            levelerLine.visibility = if (levelerEnabled) View.VISIBLE else View.GONE
            btnLevelToggle.setTextColor(
                ContextCompat.getColor(
                    this,
                    if (levelerEnabled) R.color.oneui_yellow else R.color.white
                )
            )
        }

        // FogVision Sliders
        seekDehaze.setOnSeekBarChangeListener(simpleSeek { p ->
            renderer.dehazeStrength = p / 100f
            tvDehazeVal.text = "${p}%"
            updateStatusBadge()
        })

        seekBoost.setOnSeekBarChangeListener(simpleSeek { p ->
            renderer.lowLightBoost = p / 100f
            tvBoostVal.text = "${p}%"
        })

        seekExposure.setOnSeekBarChangeListener(simpleSeek { p ->
            val cam = camera ?: return@simpleSeek
            val range = cam.cameraInfo.exposureState.exposureCompensationRange
            val evIndex = range.lower + ((range.upper - range.lower) * (p / 100f)).toInt()
            cam.cameraControl.setExposureCompensationIndex(evIndex)
            val step = cam.cameraInfo.exposureState.exposureCompensationStep.toFloat()
            tvEvVal.text = String.format(Locale.US, "%+.1f EV", evIndex * step)
        })

        // Pro Hardware Sliders (ISO, Shutter Speed, Manual Focus)
        seekIso.setOnSeekBarChangeListener(simpleSeek { p ->
            val iso = isoMin + ((isoMax - isoMin) * (p / 100f)).toInt()
            tvIsoVal.text = "ISO $iso"
            applyProHardwareSettings(iso = iso)
        })

        val shutterTableNs = longArrayOf(
            250_000L,      // 1/4000s
            500_000L,      // 1/2000s
            1_000_000L,    // 1/1000s
            2_000_000L,    // 1/500s
            4_000_000L,    // 1/250s
            8_333_333L,    // 1/120s
            16_666_666L,   // 1/60s
            33_333_333L,   // 1/30s
            66_666_666L,   // 1/15s
            125_000_000L,  // 1/8s
            250_000_000L,  // 1/4s
            500_000_000L   // 1/2s
        )
        val shutterLabels = arrayOf(
            "1/4000", "1/2000", "1/1000", "1/500", "1/250", "1/120",
            "1/60", "1/30", "1/15", "1/8", "1/4", "1/2s"
        )
        seekShutterSpeed.max = shutterTableNs.size - 1
        seekShutterSpeed.setOnSeekBarChangeListener(simpleSeek { p ->
            val idx = p.coerceIn(0, shutterTableNs.size - 1)
            tvShutterVal.text = shutterLabels[idx]
            applyProHardwareSettings(exposureNs = shutterTableNs[idx])
        })

        seekFocus.setOnSeekBarChangeListener(simpleSeek { p ->
            val diopters = (p / 100f) * minFocusDist
            tvFocusVal.text = if (p == 0) "∞" else String.format(Locale.US, "%.1f", diopters)
            applyProHardwareSettings(focusDiopters = diopters)
        })

        btnProAuto.setOnClickListener {
            resetProToAuto()
            Toast.makeText(this, "Pro controls reset to AUTO", Toast.LENGTH_SHORT).show()
        }

        // Zoom Pill Buttons
        zoomButtons.forEach { (btn, targetZoom) ->
            btn.setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                setCameraZoom(targetZoom)
            }
        }

        // Mode Switcher Bar
        modeButtons.forEach { (btn, mode) ->
            btn.setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                switchMode(mode, rebind = true)
            }
        }

        // Shutter Button (Photo or Video Record)
        btnShutter.setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            view.animate().scaleX(0.88f).scaleY(0.88f).setDuration(70).withEndAction {
                view.animate().scaleX(1f).scaleY(1f).setDuration(90).start()
            }.start()

            if (currentMode == CameraMode.VIDEO) {
                toggleVideoRecording()
            } else {
                triggerPhotoCaptureWithTimer()
            }
        }

        // Gallery Preview
        ivGalleryThumb.setOnClickListener {
            val uri = lastSavedUri
            if (uri != null) {
                val mime = if (currentMode == CameraMode.VIDEO) "video/*" else "image/*"
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, mime)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(intent)
            } else {
                Toast.makeText(this, "Capture a photo or video first", Toast.LENGTH_SHORT).show()
            }
        }

        // Switch Front/Back Camera
        findViewById<ImageButton>(R.id.btnSwitchCamera).setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            if (activeRecording != null) return@setOnClickListener
            lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK) {
                CameraSelector.LENS_FACING_FRONT
            } else {
                CameraSelector.LENS_FACING_BACK
            }
            startCamera()
        }
    }

    private fun switchMode(mode: CameraMode, rebind: Boolean) {
        if (activeRecording != null) {
            activeRecording?.stop()
            activeRecording = null
        }
        val needsRebind = rebind && (
            (currentMode == CameraMode.VIDEO) != (mode == CameraMode.VIDEO)
        )
        currentMode = mode

        modeButtons.forEach { (tv, m) ->
            val active = (m == mode)
            tv.setTextColor(
                ContextCompat.getColor(
                    this,
                    if (active) R.color.oneui_yellow else R.color.text_secondary
                )
            )
            tv.setBackgroundResource(if (active) R.drawable.bg_mode_active else 0)
        }

        btnShutter.setBackgroundResource(
            if (mode == CameraMode.VIDEO) R.drawable.bg_shutter_video else R.drawable.bg_shutter_button
        )

        quickControlsPanel.visibility = View.GONE
        proControlsPanel.visibility = if (mode == CameraMode.PRO) View.VISIBLE else View.GONE

        when (mode) {
            CameraMode.PHOTO -> {
                resetProToAuto()
                seekDehaze.progress = 0
                seekBoost.progress = 0
                seekExposure.progress = 50
            }
            CameraMode.FOG_VISION -> {
                resetProToAuto()
                seekDehaze.progress = 65
                seekBoost.progress = 25
                seekExposure.progress = 50
            }
            CameraMode.NIGHT_FOG -> {
                resetProToAuto()
                seekDehaze.progress = 55
                seekBoost.progress = 72
                seekExposure.progress = 42
            }
            CameraMode.VIDEO -> {
                resetProToAuto()
                seekDehaze.progress = 55
                seekBoost.progress = 20
                seekExposure.progress = 50
            }
            CameraMode.PRO -> {
                seekDehaze.progress = 40
                seekBoost.progress = 20
            }
        }

        updateStatusBadge()
        if (needsRebind) {
            startCamera()
        }
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun applyProHardwareSettings(
        iso: Int? = null,
        exposureNs: Long? = null,
        focusDiopters: Float? = null
    ) {
        val cam = camera ?: return
        proManualActive = true
        val builder = CaptureRequestOptions.Builder()

        if (iso != null || exposureNs != null) {
            builder.setCaptureRequestOption(
                CaptureRequest.CONTROL_AE_MODE,
                CaptureRequest.CONTROL_AE_MODE_OFF
            )
            iso?.let {
                builder.setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, it)
            }
            exposureNs?.let {
                builder.setCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME, it)
            }
        }
        if (focusDiopters != null) {
            builder.setCaptureRequestOption(
                CaptureRequest.CONTROL_AF_MODE,
                CaptureRequest.CONTROL_AF_MODE_OFF
            )
            builder.setCaptureRequestOption(CaptureRequest.LENS_FOCUS_DISTANCE, focusDiopters)
        }
        Camera2CameraControl.from(cam.cameraControl).addCaptureRequestOptions(builder.build())
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun resetProToAuto() {
        val cam = camera ?: return
        if (!proManualActive) return
        proManualActive = false
        val autoOptions = CaptureRequestOptions.Builder()
            .setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
            .setCaptureRequestOption(
                CaptureRequest.CONTROL_AF_MODE,
                CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
            )
            .build()
        Camera2CameraControl.from(cam.cameraControl).setCaptureRequestOptions(autoOptions)
        tvIsoVal.text = "AUTO"
        tvShutterVal.text = "AUTO"
        tvFocusVal.text = "AF"
    }

    private fun triggerPhotoCaptureWithTimer() {
        if (timerSeconds == 0) {
            captureHighResPhoto()
            return
        }
        tvCountdown.visibility = View.VISIBLE
        object : CountDownTimer(timerSeconds * 1000L, 1000L) {
            override fun onTick(millisUntilFinished: Long) {
                tvCountdown.text = ((millisUntilFinished / 1000L) + 1).toString()
            }
            override fun onFinish() {
                tvCountdown.visibility = View.GONE
                captureHighResPhoto()
            }
        }.start()
    }

    private fun captureHighResPhoto() {
        val capture = imageCapture ?: return

        // Visual shutter feedback
        flashOverlay.alpha = 0.65f
        flashOverlay.visibility = View.VISIBLE
        flashOverlay.animate().alpha(0f).setDuration(160).withEndAction {
            flashOverlay.visibility = View.GONE
        }.start()

        val useDehaze = renderer.dehazeStrength > 0.01f || renderer.lowLightBoost > 0.01f

        if (!useDehaze) {
            // Native 12MP JPEG directly from S24 Ultra ISP
            val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val contentValues = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "FogVisor_12MP_$timestamp.jpg")
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/FogVisor")
                }
            }
            val outputOptions = ImageCapture.OutputFileOptions.Builder(
                contentResolver,
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                contentValues
            ).build()

            capture.takePicture(
                outputOptions,
                cameraExecutor,
                object : ImageCapture.OnImageSavedCallback {
                    override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                        val uri = output.savedUri
                        runOnUiThread {
                            if (uri != null) {
                                lastSavedUri = uri
                                ivGalleryThumb.setImageURI(uri)
                                Toast.makeText(
                                    this@MainActivity,
                                    "Saved 12MP photo to Pictures/FogVisor",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    }

                    override fun onError(exc: ImageCaptureException) {
                        runOnUiThread {
                            Toast.makeText(
                                this@MainActivity,
                                "Capture failed: ${exc.message}",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                }
            )
        } else {
            // Capture full 12MP ImageProxy and apply FogVisor dehaze at full resolution
            val d = renderer.dehazeStrength
            val b = renderer.lowLightBoost
            val c = renderer.contrastBoost

            capture.takePicture(
                cameraExecutor,
                object : ImageCapture.OnImageCapturedCallback() {
                    override fun onCaptureSuccess(image: ImageProxy) {
                        try {
                            val buffer = image.planes[0].buffer
                            val bytes = ByteArray(buffer.remaining())
                            buffer.get(bytes)
                            val rotation = image.imageInfo.rotationDegrees
                            image.close()

                            var bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                            if (rotation != 0) {
                                val matrix = Matrix().apply { postRotate(rotation.toFloat()) }
                                val rotated = Bitmap.createBitmap(
                                    bmp, 0, 0, bmp.width, bmp.height, matrix, true
                                )
                                bmp.recycle()
                                bmp = rotated
                            }

                            val processed = FullResDehazer.process(bmp, d, b, c)
                            bmp.recycle()

                            val uri = saveBitmapToGallery(processed)
                            val thumb = Bitmap.createScaledBitmap(processed, 160, 160, true)
                            val mp = String.format(
                                Locale.US,
                                "%.1fMP",
                                (processed.width * processed.height) / 1_000_000f
                            )
                            processed.recycle()

                            runOnUiThread {
                                if (uri != null) {
                                    lastSavedUri = uri
                                    ivGalleryThumb.setImageBitmap(thumb)
                                    Toast.makeText(
                                        this@MainActivity,
                                        "Saved $mp FogVisor photo",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            }
                        } catch (e: Exception) {
                            runOnUiThread {
                                Toast.makeText(
                                    this@MainActivity,
                                    "Processing error: ${e.message}",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    }

                    override fun onError(exc: ImageCaptureException) {
                        runOnUiThread {
                            Toast.makeText(
                                this@MainActivity,
                                "Capture failed: ${exc.message}",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                }
            )
        }
    }

    private fun toggleVideoRecording() {
        val currentRec = activeRecording
        if (currentRec != null) {
            currentRec.stop()
            activeRecording = null
            return
        }

        val vc = videoCapture ?: return
        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val contentValues = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "FogVisor_Video_$timestamp")
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/FogVisor")
            }
        }
        val mediaStoreOutput = MediaStoreOutputOptions.Builder(
            contentResolver,
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        ).setContentValues(contentValues).build()

        var pending = vc.output.prepareRecording(this, mediaStoreOutput)
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            pending = pending.withAudioEnabled()
        }

        activeRecording = pending.start(ContextCompat.getMainExecutor(this)) { event ->
            when (event) {
                is VideoRecordEvent.Start -> {
                    tvRecordingTimer.visibility = View.VISIBLE
                    btnShutter.setBackgroundResource(R.drawable.bg_shutter_recording)
                }
                is VideoRecordEvent.Status -> {
                    val secs = TimeUnit.NANOSECONDS.toSeconds(event.recordingStats.recordedDurationNanos)
                    tvRecordingTimer.text = String.format(Locale.US, "● %02d:%02d", secs / 60, secs % 60)
                }
                is VideoRecordEvent.Finalize -> {
                    tvRecordingTimer.visibility = View.GONE
                    btnShutter.setBackgroundResource(R.drawable.bg_shutter_video)
                    activeRecording = null
                    if (!event.hasError()) {
                        lastSavedUri = event.outputResults.outputUri
                        Toast.makeText(this, "Video saved to Movies/FogVisor", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    private fun saveBitmapToGallery(bitmap: Bitmap): Uri? {
        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "FogVisor_$timestamp.jpg")
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/FogVisor")
            }
        }
        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
        if (uri != null) {
            contentResolver.openOutputStream(uri)?.use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 96, out)
            }
        }
        return uri
    }

    private fun updateStatusBadge() {
        val dehazePct = (renderer.dehazeStrength * 100).toInt()
        val splitTag = if (renderer.splitScreen) " • SPLIT" else ""
        tvStatusBadge.text = when (currentMode) {
            CameraMode.VIDEO -> "UHD 4K • OIS$splitTag"
            CameraMode.PHOTO -> "12MP • OIS"
            CameraMode.PRO -> "PRO 12MP • FOG ${dehazePct}%"
            else -> "12MP • FOG ${dehazePct}%$splitTag"
        }
    }

    private fun setupGestures() {
        scaleGestureDetector = ScaleGestureDetector(
            this,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    setCameraZoom(currentZoom * detector.scaleFactor)
                    return true
                }
            }
        )

        glView.setOnTouchListener { view, event ->
            scaleGestureDetector.onTouchEvent(event)
            if (event.action == MotionEvent.ACTION_UP && !scaleGestureDetector.isInProgress) {
                triggerTapToFocus(event.x, event.y, view.width.toFloat(), view.height.toFloat())
            }
            true
        }
    }

    private fun triggerTapToFocus(x: Float, y: Float, width: Float, height: Float) {
        val cam = camera ?: return
        val factory = SurfaceOrientedMeteringPointFactory(width, height)
        val point = factory.createPoint(x, y)
        val action = FocusMeteringAction.Builder(point)
            .setAutoCancelDuration(3, TimeUnit.SECONDS)
            .build()
        cam.cameraControl.startFocusAndMetering(action)

        focusRing.x = x - focusRing.width / 2f
        focusRing.y = y - focusRing.height / 2f
        focusRing.alpha = 1f
        focusRing.scaleX = 1.25f
        focusRing.scaleY = 1.25f
        focusRing.visibility = View.VISIBLE
        focusRing.animate()
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(150)
            .withEndAction {
                focusRing.animate().alpha(0f).setStartDelay(900).setDuration(300).start()
            }.start()
    }

    private fun setCameraZoom(targetZoom: Float) {
        val cam = camera ?: return
        val zoomState = cam.cameraInfo.zoomState.value ?: return
        val clamped = targetZoom.coerceIn(zoomState.minZoomRatio, zoomState.maxZoomRatio)
        currentZoom = clamped
        cam.cameraControl.setZoomRatio(clamped)
        updateZoomPillHighlight(clamped)
    }

    private fun updateZoomPillHighlight(zoom: Float) {
        var closestBtn: TextView? = null
        var minDiff = Float.MAX_VALUE
        zoomButtons.forEach { (btn, ratio) ->
            val diff = abs(zoom - ratio)
            if (diff < minDiff) {
                minDiff = diff
                closestBtn = btn
            }
        }
        zoomButtons.forEach { (btn, _) ->
            val active = (btn == closestBtn)
            btn.setBackgroundResource(
                if (active) R.drawable.bg_zoom_circle_active else R.drawable.bg_zoom_circle_inactive
            )
            btn.setTextColor(
                ContextCompat.getColor(this, if (active) R.color.oneui_yellow else R.color.white)
            )
        }
    }

    private fun checkPermissionsAndStart() {
        val needed = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.CAMERA)
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.RECORD_AUDIO)
        }
        if (needed.isEmpty()) {
            startCamera()
        } else {
            requestPermissionsLauncher.launch(needed.toTypedArray())
        }
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun startCamera() {
        val st = renderer.getCurrentSurfaceTexture() ?: return
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            val provider = providerFuture.get()

            val ratioStrategy = if (aspectRatioIndex == 0 && currentMode != CameraMode.VIDEO) {
                AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY
            } else {
                AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY
            }

            // High-resolution Preview Selector (Fixes the 144p fallback bug!)
            val previewResSelector = ResolutionSelector.Builder()
                .setAspectRatioStrategy(ratioStrategy)
                .setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY)
                .build()

            val previewBuilder = Preview.Builder()
                .setResolutionSelector(previewResSelector)

            Camera2Interop.Extender(previewBuilder)
                .setCaptureRequestOption(
                    CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                    CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON
                )
                .setCaptureRequestOption(
                    CaptureRequest.NOISE_REDUCTION_MODE,
                    CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY
                )

            val preview = previewBuilder.build().apply {
                setSurfaceProvider(ContextCompat.getMainExecutor(this@MainActivity)) { request ->
                    // CRITICAL FIX: Set SurfaceTexture buffer to full requested resolution
                    // BEFORE creating Surface so S24 Ultra streams crisp HD/QHD instead of 144p!
                    val res = request.resolution
                    st.setDefaultBufferSize(res.width, res.height)
                    renderer.setCameraInputSize(res.width, res.height)
                    val surface = Surface(st)
                    request.provideSurface(surface, cameraExecutor) {
                        surface.release()
                    }
                }
            }

            val selector = CameraSelector.Builder()
                .requireLensFacing(lensFacing)
                .build()

            provider.unbindAll()

            if (currentMode == CameraMode.VIDEO) {
                val recorder = Recorder.Builder()
                    .setQualitySelector(
                        QualitySelector.fromOrderedList(
                            listOf(Quality.UHD, Quality.FHD, Quality.HD)
                        )
                    )
                    .build()
                videoCapture = VideoCapture.withOutput(recorder)
                imageCapture = null
                camera = provider.bindToLifecycle(this, selector, preview, videoCapture)
            } else {
                val captureResSelector = ResolutionSelector.Builder()
                    .setAspectRatioStrategy(ratioStrategy)
                    .setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY)
                    .build()

                imageCapture = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                    .setFlashMode(flashMode)
                    .setResolutionSelector(captureResSelector)
                    .build()
                videoCapture = null
                camera = provider.bindToLifecycle(this, selector, preview, imageCapture)
            }

            // Query hardware ISO & Focus ranges for Pro mode
            camera?.cameraInfo?.let { info ->
                val c2Info = Camera2CameraInfo.from(info)
                c2Info.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)?.let { range ->
                    isoMin = range.lower
                    isoMax = range.upper.coerceAtMost(6400)
                }
                c2Info.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE)?.let { minF ->
                    if (minF > 0f) minFocusDist = minF
                }
            }

            currentZoom = 1.0f
            updateZoomPillHighlight(1.0f)
            updateStatusBadge()
        }, ContextCompat.getMainExecutor(this))
    }

    // Horizon Leveler via Accelerometer
    override fun onSensorChanged(event: SensorEvent?) {
        if (!levelerEnabled || event == null) return
        val x = event.values[0]
        val y = event.values[1]
        val angleDeg = Math.toDegrees(atan2(x.toDouble(), y.toDouble())).toFloat()
        levelerLine.rotation = -angleDeg
        val isLevel = abs(angleDeg) < 1.5f
        levelerLine.setBackgroundColor(
            ContextCompat.getColor(
                this,
                if (isLevel) R.color.oneui_yellow else R.color.leveler_neutral
            )
        )
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    private fun simpleSeek(onChange: (Int) -> Unit) = object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
            if (fromUser) onChange(p)
        }
        override fun onStartTrackingTouch(sb: SeekBar?) {}
        override fun onStopTrackingTouch(sb: SeekBar?) {}
    }

    override fun onResume() {
        super.onResume()
        glView.onResume()
        accelerometer?.let {
            sensorManager?.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
        }
    }

    override fun onPause() {
        super.onPause()
        glView.onPause()
        sensorManager?.unregisterListener(this)
    }
}
