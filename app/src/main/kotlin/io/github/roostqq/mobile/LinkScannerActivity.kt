package io.github.roostqq.mobile

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Size
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import com.google.zxing.BinaryBitmap
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader

/** Non-exported, in-memory QR reader. Camera frames and unrecognised codes have no external destination. */
class LinkScannerActivity : Activity(), TextureView.SurfaceTextureListener {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var preview: TextureView
    private lateinit var status: TextView
    private var processing: HandlerThread? = null
    private var camera: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var frames: ImageReader? = null
    private var displaySurface: Surface? = null
    private var resumed = false
    @Volatile private var generation = 0

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        with(Ui(this)) {
            val root = column()
            root.setBackgroundColor(bg)
            val title = root.row()
            title.iconButton(R.drawable.ic_back, "返回") { finish() }
            title.label("扫描电脑配对码", 19, ink, true)
            val window = FrameLayout(this@LinkScannerActivity)
            root.put(window, height = 0, weight = 1f)
            preview = TextureView(this@LinkScannerActivity).also { it.surfaceTextureListener = this@LinkScannerActivity }
            window.addView(preview, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.CENTER))
            status = root.label("将桌面版「手机联动」里的二维码放在画面中央", 15, ink, true, top = 16, center = true)
            status.pad(18, 4)
            root.link("返回手动配对") {
                setResult(RESULT_CANCELED, Intent().putExtra("manual", true))
                finish()
            }
            root.setOnApplyWindowInsetsListener { view, insets ->
                @Suppress("DEPRECATION")
                if (android.os.Build.VERSION.SDK_INT >= 30) {
                    val edges = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                    view.setPadding(edges.left, edges.top, edges.right, edges.bottom)
                } else view.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                    insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
                insets
            }
            setContentView(root)
        }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        preview.surfaceTexture?.let { open(it) }
    }

    override fun onPause() {
        resumed = false
        release()
        super.onPause()
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) = open(texture)
    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean { release(); return true }
    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {
        release()
        open(texture)
    }

    private fun release() {
        generation++
        session?.close()
        camera?.close()
        frames?.close()
        displaySurface?.release()
        processing?.quitSafely()
        session = null
        camera = null
        frames = null
        displaySurface = null
        processing = null
    }

    private fun unavailable(id: Int) {
        if (id != generation) return
        release()
        status.text = "相机暂时不可用。请返回后手动输入电脑上的地址和配对码。"
    }

    @SuppressLint("MissingPermission")
    private fun open(texture: SurfaceTexture) {
        if (!resumed || processing != null || isFinishing) return
        val id = ++generation
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return unavailable(id)
        try {
            val manager = getSystemService(CameraManager::class.java)
            val identifier = manager.cameraIdList.firstOrNull {
                manager.getCameraCharacteristics(it)[CameraCharacteristics.LENS_FACING] == CameraCharacteristics.LENS_FACING_BACK
            } ?: return unavailable(id)
            val info = manager.getCameraCharacteristics(identifier)
            val sizes = info[CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP] ?: return unavailable(id)
            val readable = sizes.getOutputSizes(ImageFormat.YUV_420_888).toSet()
            val size = sizes.getOutputSizes(SurfaceTexture::class.java)
                .filter { it in readable && it.width <= 1280 && it.height <= 960 }.maxByOrNull { it.width * it.height }
                ?: return unavailable(id)
            val focus = info[CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES]
                ?.contains(CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE) == true
            texture.setDefaultBufferSize(size.width, size.height)
            transform(size, info[CameraCharacteristics.SENSOR_ORIENTATION] ?: 90)
            val surface = Surface(texture).also { displaySurface = it }
            val worker = HandlerThread("roost-qr").also { processing = it; it.start() }
            val reader = ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, 3).also { frames = it }
            val decoder = QRCodeReader()
            var last = 0L
            reader.setOnImageAvailableListener({ source ->
                if (generation != id) return@setOnImageAvailableListener
                runCatching {
                    source.acquireLatestImage()?.use { frame ->
                        val at = SystemClock.elapsedRealtime()
                        if (at - last < 220L) return@use
                        last = at
                        val plane = frame.planes[0]
                        if (plane.pixelStride != 1) return@use
                        val y = ByteArray(plane.buffer.remaining()).also { plane.buffer.get(it) }
                        val data = PlanarYUVLuminanceSource(y, plane.rowStride, frame.height, 0, 0, frame.width, frame.height, false)
                        val text = try { decoder.decode(BinaryBitmap(HybridBinarizer(data))).text }
                            finally { decoder.reset() }
                        if (text.length > 150 || !text.startsWith("ROOST1:")) return@use
                        Invitation.parse(text)
                        main.post {
                            if (id == generation && resumed && !isFinishing) {
                                release()
                                setResult(RESULT_OK, Intent().putExtra("invitation", text))
                                finish()
                            }
                        }
                    }
                }
            }, Handler(worker.looper))
            manager.openCamera(identifier, object : CameraDevice.StateCallback() {
                override fun onOpened(device: CameraDevice) {
                    if (generation != id) { device.close(); return }
                    camera = device
                    attach(id, device, listOf(surface, reader.surface), focus)
                }
                override fun onDisconnected(device: CameraDevice) { device.close(); unavailable(id) }
                override fun onError(device: CameraDevice, error: Int) { device.close(); unavailable(id) }
            }, main)
        } catch (_: Exception) { unavailable(id) }
    }

    @Suppress("DEPRECATION")
    private fun transform(size: Size, orientation: Int) {
        val rotation = windowManager.defaultDisplay.rotation * 90
        val swap = (orientation - rotation) % 180 != 0
        val width = preview.width.toFloat()
        val height = preview.height.toFloat()
        val targetWidth = if (swap) size.height else size.width
        val targetHeight = if (swap) size.width else size.height
        val scale = maxOf(width / targetWidth, height / targetHeight)
        preview.setTransform(Matrix().apply {
            val rotated = rotation % 180 != 0
            setScale((if (rotated) targetHeight else targetWidth) * scale / width,
                (if (rotated) targetWidth else targetHeight) * scale / height, width / 2f, height / 2f)
            postRotate(-rotation.toFloat(), width / 2f, height / 2f)
        })
    }

    @Suppress("DEPRECATION")
    private fun attach(id: Int, device: CameraDevice, targets: List<Surface>, focus: Boolean) {
        try {
            device.createCaptureSession(targets, object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(opened: CameraCaptureSession) {
                    if (id != generation) { opened.close(); return }
                    session = opened
                    try {
                        val request = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                            targets.forEach(::addTarget)
                            if (focus) set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                        }.build()
                        opened.setRepeatingRequest(request, null, main)
                    } catch (_: Exception) { unavailable(id) }
                }
                override fun onConfigureFailed(failed: CameraCaptureSession) = unavailable(id)
            }, main)
        } catch (_: Exception) { unavailable(id) }
    }
}
