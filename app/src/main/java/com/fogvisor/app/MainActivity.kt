package com.fogvisor.app

import android.Manifest
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.hardware.camera2.CaptureRequest
import android.net.Uri
import android.opengl.GLSurfaceView
import android.os.Build
import android.os.Bundle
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
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceOrientedMeteringPointFactory
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity() {

    private lateinit var glView: GLSurfaceView
    private lateinit var renderer: FogRenderer
    private lateinit var quickControlsPanel: LinearLayout
    private lateinit var gridOverlay: View
    private lateinit var focusRing: View
    private lateinit var flashOverlay: View
    private lateinit var tvStatusBadge: TextView
    private lateinit var ivGalleryThumb: ImageView
    private lateinit var btnTorch: ImageButton
    private lateinit var btnQuickControls: ImageButton
    private lateinit var btnSplitToggle: TextView
    private lateinit var btnGridToggle: TextView
    private lateinit var seekDehaze: SeekBar
    private lateinit var seekBoost: SeekBar
    private lateinit var seekExposure: SeekBar
    private lateinit var tvDehazeVal: TextView
    private lateinit var tvBoostVal: TextView
    private lateinit var tvEvVal: TextView

    private lateinit var zoomButtons: List<Pair<TextView, Float>>
    private lateinit var modeButtons: List<TextView>

    private val cameraExecutor = Executors.newSingleThreadExecutor()
    private var camera: Camera? = null
    private var glSurface: Surface? = null
    private var lensFacing = CameraSelector.LENS_FACING_BACK
    private var torchEnabled = false
    private var lastSavedUri: Uri? = null
    private var currentZoom = 1.0f

    private lateinit var scaleGestureDetector: ScaleGestureDetector

    private val requestPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startCamera()
        else Toast.makeText(this, "Camera permission is required", Toast.LENGTH_LONG).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableImmersiveMode()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_main)

        bindViews()
        setupRenderer()
        setupOneUiControls()
        setupGestures()
        applyModePreset(0) // Default: FOG mode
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
        gridOverlay = findViewById(R.id.gridOverlay)
        focusRing = findViewById(R.id.focusRing)
        flashOverlay = findViewById(R.id.flashOverlay)
        tvStatusBadge = findViewById(R.id.tvStatusBadge)
        ivGalleryThumb = findViewById(R.id.ivGalleryThumb)
        btnTorch = findViewById(R.id.btnTorch)
        btnQuickControls = findViewById(R.id.btnQuickControls)
        btnSplitToggle = findViewById(R.id.btnSplitToggle)
        btnGridToggle = findViewById(R.id.btnGridToggle)
        seekDehaze = findViewById(R.id.seekDehaze)
        seekBoost = findViewById(R.id.seekBoost)
        seekExposure = findViewById(R.id.seekExposure)
        tvDehazeVal = findViewById(R.id.tvDehazeVal)
        tvBoostVal = findViewById(R.id.tvBoostVal)
        tvEvVal = findViewById(R.id.tvEvVal)

        // Galaxy S24 Ultra lens zoom pills
        zoomButtons = listOf(
            findViewById<TextView>(R.id.btnZoom06) to 0.6f,
            findViewById<TextView>(R.id.btnZoom1) to 1.0f,
            findViewById<TextView>(R.id.btnZoom2) to 2.0f,
            findViewById<TextView>(R.id.btnZoom3) to 3.0f,
            findViewById<TextView>(R.id.btnZoom5) to 5.0f
        )

        modeButtons = listOf(
            findViewById(R.id.modeFog),
            findViewById(R.id.modeNightFog),
            findViewById(R.id.modeProFog),
            findViewById(R.id.modeRaw)
        )
    }

    private fun setupRenderer() {
        glView.setEGLContextClientVersion(3)
        renderer = FogRenderer(
            onSurfaceReady = { surface ->
                glSurface = surface
                runOnUiThread { checkPermissionAndStart() }
            },
            requestRender = { glView.requestRender() }
        )
        glView.setRenderer(renderer)
        glView.renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
    }

    private fun setupOneUiControls() {
        // One UI 4-dot Quick Controls floating drawer toggle
        btnQuickControls.setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            val show = quickControlsPanel.visibility != View.VISIBLE
            quickControlsPanel.visibility = if (show) View.VISIBLE else View.GONE
            btnQuickControls.isSelected = show
        }

        // Torch toggle
        btnTorch.setOnClickListener {
            torchEnabled = !torchEnabled
            camera?.cameraControl?.enableTorch(torchEnabled)
            btnTorch.setImageResource(
                if (torchEnabled) R.drawable.ic_flash_on else R.drawable.ic_flash_off
            )
        }

        // Zoom pill buttons
        zoomButtons.forEach { (btn, targetZoom) ->
            btn.setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                setCameraZoom(targetZoom)
            }
        }

        // Mode switcher bar
        modeButtons.forEachIndexed { index, btn ->
            btn.setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                applyModePreset(index)
            }
        }

        // Quick Controls Panel toggles
        btnSplitToggle.setOnClickListener {
            renderer.splitScreen = !renderer.splitScreen
            btnSplitToggle.isSelected = renderer.splitScreen
            btnSplitToggle.setTextColor(
                ContextCompat.getColor(
                    this,
                    if (renderer.splitScreen) R.color.oneui_yellow else R.color.white
                )
            )
            updateStatusBadge()
        }

        btnGridToggle.setOnClickListener {
            val visible = gridOverlay.visibility != View.VISIBLE
            gridOverlay.visibility = if (visible) View.VISIBLE else View.GONE
            btnGridToggle.setTextColor(
                ContextCompat.getColor(
                    this,
                    if (visible) R.color.oneui_yellow else R.color.white
                )
            )
        }

        // Sliders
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

        // One UI Shutter Button
        val shutterBtn = findViewById<View>(R.id.btnShutter)
        shutterBtn.setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            view.animate().scaleX(0.88f).scaleY(0.88f).setDuration(70).withEndAction {
                view.animate().scaleX(1f).scaleY(1f).setDuration(90).start()
            }.start()
            captureDehazedPhoto()
        }

        // Gallery Thumbnail Button
        ivGalleryThumb.setOnClickListener {
            val uri = lastSavedUri
            if (uri != null) {
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "image/*")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(intent)
            } else {
                Toast.makeText(this, "Capture a photo first", Toast.LENGTH_SHORT).show()
            }
        }

        // Switch Front/Back Camera
        findViewById<ImageButton>(R.id.btnSwitchCamera).setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK) {
                CameraSelector.LENS_FACING_FRONT
            } else {
                CameraSelector.LENS_FACING_BACK
            }
            startCamera()
        }
    }

    private fun applyModePreset(modeIndex: Int) {
        modeButtons.forEachIndexed { i, tv ->
            val active = (i == modeIndex)
            tv.setTextColor(
                ContextCompat.getColor(this, if (active) R.color.oneui_yellow else R.color.text_secondary)
            )
            tv.setBackgroundResource(if (active) R.drawable.bg_mode_active else 0)
        }

        when (modeIndex) {
            0 -> { // FOG
                seekDehaze.progress = 65
                seekBoost.progress = 30
                seekExposure.progress = 50
                quickControlsPanel.visibility = View.GONE
            }
            1 -> { // NIGHT FOG
                seekDehaze.progress = 55
                seekBoost.progress = 70
                seekExposure.progress = 42 // Slightly lower EV to tame oncoming headlights
                quickControlsPanel.visibility = View.GONE
            }
            2 -> { // PRO FOG
                seekDehaze.progress = 75
                seekBoost.progress = 40
                quickControlsPanel.visibility = View.VISIBLE
            }
            3 -> { // RAW
                seekDehaze.progress = 0
                seekBoost.progress = 0
                seekExposure.progress = 50
                quickControlsPanel.visibility = View.GONE
            }
        }
        updateStatusBadge()
    }

    private fun updateStatusBadge() {
        val dehazePct = (renderer.dehazeStrength * 100).toInt()
        val splitTag = if (renderer.splitScreen) " • SPLIT" else ""
        tvStatusBadge.text = if (dehazePct == 0) {
            "RAW • OIS$splitTag"
        } else {
            "FOGVISOR ${dehazePct}% • OIS$splitTag"
        }
    }

    private fun setupGestures() {
        scaleGestureDetector = ScaleGestureDetector(
            this,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    val newZoom = currentZoom * detector.scaleFactor
                    setCameraZoom(newZoom)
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
            .setDuration(160)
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
            val diff = kotlin.math.abs(zoom - ratio)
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

    private fun captureDehazedPhoto() {
        // Shutter flash visual feedback
        flashOverlay.alpha = 0.7f
        flashOverlay.visibility = View.VISIBLE
        flashOverlay.animate().alpha(0f).setDuration(180).withEndAction {
            flashOverlay.visibility = View.GONE
        }.start()

        renderer.captureNextFrame { bitmap ->
            cameraExecutor.execute {
                val uri = saveBitmapToGallery(bitmap)
                runOnUiThread {
                    if (uri != null) {
                        lastSavedUri = uri
                        ivGalleryThumb.setImageBitmap(bitmap)
                        Toast.makeText(this, "Saved to Pictures/FogVisor", Toast.LENGTH_SHORT).show()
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
                bitmap.compress(Bitmap.CompressFormat.JPEG, 95, out)
            }
        }
        return uri
    }

    private fun checkPermissionAndStart() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            startCamera()
        } else {
            requestPermission.launch(Manifest.permission.CAMERA)
        }
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun startCamera() {
        val surface = glSurface ?: return
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            val provider = providerFuture.get()
            val previewBuilder = Preview.Builder()

            val extender = Camera2Interop.Extender(previewBuilder)
                .setCaptureRequestOption(
                    CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                    CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON
                )
                .setCaptureRequestOption(
                    CaptureRequest.NOISE_REDUCTION_MODE,
                    CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY
                )
                .setCaptureRequestOption(
                    CaptureRequest.EDGE_MODE,
                    CaptureRequest.EDGE_MODE_OFF
                )

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                extender.setCaptureRequestOption(
                    CaptureRequest.CONTROL_AE_MODE,
                    CaptureRequest.CONTROL_AE_MODE_ON_LOW_LIGHT_BOOST_BRIGHTNESS_PRIORITY
                )
            }

            val preview = previewBuilder.build().apply {
                setSurfaceProvider(cameraExecutor) { request ->
                    request.provideSurface(surface, cameraExecutor) { }
                }
            }

            val selector = CameraSelector.Builder()
                .requireLensFacing(lensFacing)
                .build()

            provider.unbindAll()
            camera = provider.bindToLifecycle(this, selector, preview)
            currentZoom = 1.0f
            updateZoomPillHighlight(1.0f)
        }, ContextCompat.getMainExecutor(this))
    }

    private fun simpleSeek(onChange: (Int) -> Unit) = object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) = onChange(p)
        override fun onStartTrackingTouch(sb: SeekBar?) {}
        override fun onStopTrackingTouch(sb: SeekBar?) {}
    }

    override fun onResume() {
        super.onResume()
        glView.onResume()
    }

    override fun onPause() {
        super.onPause()
        glView.onPause()
    }
}
