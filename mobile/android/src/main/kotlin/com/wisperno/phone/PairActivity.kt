package com.wisperno.phone

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.wisperno.phone.link.LinkClient
import com.wisperno.phone.link.LinkException
import com.wisperno.phone.link.PairingInfo
import com.wisperno.phone.link.str
import java.io.IOException

/**
 * Scans the pairing QR code that "Pair a New Phone" shows on the laptop (or takes the pasted code),
 * saves it, and connects once to finish pairing.
 */
class PairActivity : Activity() {
    private lateinit var texture: TextureView
    private lateinit var hint: TextView
    private var camThread: HandlerThread? = null
    private var camHandler: Handler? = null
    private var camera: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var reader: ImageReader? = null
    @Volatile private var decoding = false
    @Volatile private var found = false
    private val qr = MultiFormatReader().apply {
        setHints(mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE), DecodeHintType.TRY_HARDER to true))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val c = this
        val d = { v: Int -> Ui.dp(c, v) }
        val root = FrameLayout(c).apply { setBackgroundColor(Color.BLACK) }
        texture = TextureView(c)
        root.addView(texture, FrameLayout.LayoutParams(-1, -1))
        root.addView(ScanFrame(c), FrameLayout.LayoutParams(-1, -1))

        val top = Ui.vertical(c).apply { setPadding(d(24), d(48), d(24), 0) }
        top.addView(Ui.text(c, "Pair with your laptop", 22f, Ui.PAPER, bold = true))
        hint = Ui.text(c, "On the laptop, double-click “Pair a New Phone”. Then point this camera at the QR code.", 15f, Ui.PILL_TEXT)
        top.addView(hint, Ui.lp(top = d(8)))
        root.addView(top, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))

        val bottom = Ui.horizontal(c).apply { setPadding(d(24), 0, d(24), d(40)); gravity = Gravity.CENTER }
        bottom.addView(Ui.pill(c, "Paste code instead") { pasteDialog() }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = d(8) })
        bottom.addView(Ui.pill(c, "Cancel") { finish() }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = d(8) })
        root.addView(bottom, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        setContentView(root)
        window.statusBarColor = Color.BLACK
    }

    override fun onResume() {
        super.onResume()
        if (found) return
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) startCameraWhenReady()
        else requestPermissions(arrayOf(Manifest.permission.CAMERA), 1)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) startCameraWhenReady()
        else hint.text = "No camera permission. Use “Paste code instead”: on the laptop, open “Camera not working?” and copy the code to your phone."
    }

    override fun onPause() {
        stopCamera()
        super.onPause()
    }

    // --- camera ----------------------------------------------------------------------------------------------

    private fun startCameraWhenReady() {
        if (texture.isAvailable) openCamera()
        else texture.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(s: SurfaceTexture, w: Int, h: Int) = openCamera()
            override fun onSurfaceTextureSizeChanged(s: SurfaceTexture, w: Int, h: Int) {}
            override fun onSurfaceTextureDestroyed(s: SurfaceTexture) = true
            override fun onSurfaceTextureUpdated(s: SurfaceTexture) {}
        }
    }

    @Suppress("MissingPermission")
    private fun openCamera() {
        if (camera != null) return
        val mgr = getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val id = mgr.cameraIdList.firstOrNull {
            mgr.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
        } ?: mgr.cameraIdList.firstOrNull()
        if (id == null) { hint.text = "No camera found. Use “Paste code instead”."; return }
        val t = HandlerThread("pair-camera").apply { start() }
        camThread = t
        camHandler = Handler(t.looper)
        val w = 1280; val h = 720
        reader = ImageReader.newInstance(w, h, ImageFormat.YUV_420_888, 2).apply {
            setOnImageAvailableListener({ r -> onFrame(r) }, camHandler)
        }
        fitPreview(w, h)
        try {
            mgr.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(dev: CameraDevice) {
                    camera = dev
                    val st = texture.surfaceTexture ?: return
                    st.setDefaultBufferSize(w, h)
                    val preview = Surface(st)
                    val targets = listOf(preview, reader!!.surface)
                    @Suppress("DEPRECATION")
                    dev.createCaptureSession(targets, object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(s: CameraCaptureSession) {
                            session = s
                            val req = dev.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                targets.forEach { addTarget(it) }
                                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                            }
                            try { s.setRepeatingRequest(req.build(), null, camHandler) } catch (_: Exception) {}
                        }
                        override fun onConfigureFailed(s: CameraCaptureSession) {
                            runOnUiThread { hint.text = "The camera didn't start. Use “Paste code instead”." }
                        }
                    }, camHandler)
                }
                override fun onDisconnected(dev: CameraDevice) { dev.close(); camera = null }
                override fun onError(dev: CameraDevice, error: Int) {
                    dev.close(); camera = null
                    runOnUiThread { hint.text = "The camera is busy. Close other camera apps or use “Paste code instead”." }
                }
            }, camHandler)
        } catch (e: Exception) {
            hint.text = "The camera didn't start. Use “Paste code instead”."
        }
    }

    /** Centre-crop the landscape camera feed into the portrait screen without stretching. */
    private fun fitPreview(bufW: Int, bufH: Int) {
        texture.post {
            val vw = texture.width.toFloat(); val vh = texture.height.toFloat()
            if (vw == 0f || vh == 0f) return@post
            val content = bufH.toFloat() / bufW // portrait aspect of the rotated feed
            val view = vw / vh
            val m = Matrix()
            if (view > content) m.setScale(1f, view / content, vw / 2, vh / 2) else m.setScale(content / view, 1f, vw / 2, vh / 2)
            texture.setTransform(m)
        }
    }

    private fun onFrame(r: ImageReader) {
        val img = try { r.acquireLatestImage() } catch (e: Exception) { null } ?: return
        if (decoding || found) { img.close(); return }
        decoding = true
        try {
            val plane = img.planes[0]
            val w = img.width; val h = img.height
            val buf = plane.buffer
            val rowStride = plane.rowStride
            val data = ByteArray(w * h)
            if (rowStride == w) buf.get(data, 0, minOf(data.size, buf.remaining()))
            else for (row in 0 until h) { buf.position(row * rowStride); buf.get(data, row * w, w) }
            img.close()
            val result = try {
                qr.decodeWithState(BinaryBitmap(HybridBinarizer(PlanarYUVLuminanceSource(data, w, h, 0, 0, w, h, false))))
            } catch (e: Exception) { null } finally { qr.reset() }
            val text = result?.text
            if (text != null && text.startsWith(PairingInfo.PREFIX)) {
                found = true
                runOnUiThread { usePayload(text) }
            }
        } catch (e: Exception) {
            try { img.close() } catch (_: Exception) {}
        } finally {
            decoding = false
        }
    }

    private fun stopCamera() {
        try { session?.close() } catch (_: Exception) {}
        try { camera?.close() } catch (_: Exception) {}
        try { reader?.close() } catch (_: Exception) {}
        session = null; camera = null; reader = null
        camThread?.quitSafely(); camThread = null; camHandler = null
    }

    // --- pairing ---------------------------------------------------------------------------------------------

    private fun pasteDialog() {
        val clip = (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip
        val fromClip = clip?.getItemAt(0)?.coerceToText(this)?.toString()?.trim()
        val box = EditText(this).apply {
            hint = "WPL1:…"
            setText(if (fromClip?.startsWith(PairingInfo.PREFIX) == true) fromClip else "")
            setTextColor(Ui.PAPER); setHintTextColor(Ui.MUTED)
            minLines = 3
        }
        val wrap = FrameLayout(this).apply { setPadding(Ui.dp(this@PairActivity, 20), Ui.dp(this@PairActivity, 8), Ui.dp(this@PairActivity, 20), 0); addView(box) }
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Paste the pairing code")
            .setMessage("On the laptop's pairing page, open “Camera not working?” and copy the code.")
            .setView(wrap)
            .setPositiveButton("Pair") { _, _ -> usePayload(box.text.toString()) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun usePayload(text: String) {
        val info = try { PairingInfo.parse(text) } catch (e: IllegalArgumentException) {
            hint.text = e.message; found = false; return
        }
        stopCamera()
        val prefs = Prefs(this)
        prefs.pairing = info
        hint.text = "Found ${info.laptopName}. Connecting…"
        Thread {
            val msg: String
            var done = false
            try {
                val c = LinkClient(info, prefs.deviceName, connectTimeoutMs = 6000)
                val welcome = c.connect()
                prefs.lastHost = c.connectedHost
                prefs.pairingConfirmed = true
                c.close()
                val engine = welcome.str("engine")
                msg = "Paired with ${welcome.str("laptop", info.laptopName)} ✓" +
                    if (engine == "loading") "\nIts speech engine is still loading, give it a few seconds." else ""
                done = true
            } catch (e: LinkException) {
                prefs.pairing = null
                runOnUiThread { hint.text = "${e.message}\nMake a new code on the laptop (it lasts 10 minutes) and scan again."; found = false; startCameraWhenReady() }
                return@Thread
            } catch (e: IOException) {
                runOnUiThread {
                    hint.text = "Saved, but couldn't reach ${info.laptopName} yet.\n" +
                        "Check that Tailscale is switched on on this phone and the laptop, and that Phone Link is running. " +
                        "Then finish pairing with “Test connection” in the app within 10 minutes."
                }
                return@Thread
            }
            runOnUiThread {
                hint.text = msg
                if (done) hint.postDelayed({ finish() }, 1400)
            }
        }.start()
    }

    /** Dims the screen around a square scanning window. */
    private class ScanFrame(c: Context) : View(c) {
        private val shade = Paint().apply { color = 0x99000000.toInt() }
        private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Ui.PERIWINKLE; style = Paint.Style.STROKE; strokeWidth = Ui.dp(c, 3).toFloat()
        }
        private val clear = Paint().apply { xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.CLEAR) }
        private val box = RectF()

        init { setLayerType(LAYER_TYPE_SOFTWARE, null) }

        override fun onDraw(canvas: Canvas) {
            val s = minOf(width, height) * 0.7f
            box.set((width - s) / 2, (height - s) / 2, (width + s) / 2, (height + s) / 2)
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), shade)
            val r = Ui.dp(context, 24).toFloat()
            canvas.drawRoundRect(box, r, r, clear)
            canvas.drawRoundRect(box, r, r, edge)
        }
    }
}
