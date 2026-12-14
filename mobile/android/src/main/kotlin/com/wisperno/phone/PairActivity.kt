package com.wisperno.phone

import android.Manifest
import android.app.AlertDialog
import android.content.Context
import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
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
import java.util.concurrent.Executors

/**
 * Scans the pairing QR code that "Pair a New Phone" shows on the laptop (or takes the pasted code),
 * saves it, and connects once to finish pairing.
 */
class PairActivity : ComponentActivity() {
    private lateinit var preview: PreviewView
    private lateinit var hint: TextView
    private val frames = Executors.newSingleThreadExecutor()
    @Volatile private var found = false
    private var cameraOn = false
    private val qr = MultiFormatReader().apply {
        setHints(mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE), DecodeHintType.TRY_HARDER to true))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val c = this
        val d = { v: Int -> Ui.dp(c, v) }
        val root = FrameLayout(c).apply { setBackgroundColor(Color.BLACK) }
        preview = PreviewView(c)
        root.addView(preview, FrameLayout.LayoutParams(-1, -1))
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

    override fun onStart() {
        super.onStart()
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) startCamera()
        else requestPermissions(arrayOf(Manifest.permission.CAMERA), 1)
    }

    @Deprecated("Deprecated in Java")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        @Suppress("DEPRECATION")
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) startCamera()
        else hint.text = "No camera permission. Use “Paste code instead”: on the laptop, open “Camera not working?” and copy the code to your phone."
    }

    override fun onDestroy() {
        frames.shutdown()
        super.onDestroy()
    }

    // --- camera ----------------------------------------------------------------------------------------------

    /** CameraX picks sizes the camera supports and stops/restarts it with the screen. */
    private fun startCamera() {
        if (cameraOn) return
        val provider = ProcessCameraProvider.getInstance(this)
        provider.addListener({
            try {
                val cameras = provider.get()
                val view = Preview.Builder().build().also { it.surfaceProvider = preview.surfaceProvider }
                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
                    .also { it.setAnalyzer(frames, ::onFrame) }
                val lens = if (cameras.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)) CameraSelector.DEFAULT_BACK_CAMERA
                else CameraSelector.DEFAULT_FRONT_CAMERA
                cameras.unbindAll()
                cameras.bindToLifecycle(this, lens, view, analysis)
                cameraOn = true
            } catch (e: Exception) {
                hint.text = "The camera didn't start. Use “Paste code instead”."
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun stopCamera() {
        try { ProcessCameraProvider.getInstance(this).get().unbindAll() } catch (_: Exception) {}
        cameraOn = false
    }

    private fun onFrame(img: ImageProxy) = img.use {
        if (found) return
        val plane = img.planes[0] // brightness only: all a QR code needs
        val w = img.width; val h = img.height
        val buf = plane.buffer
        val stride = plane.rowStride
        val data = ByteArray(w * h)
        if (stride == w) buf.get(data, 0, minOf(data.size, buf.remaining()))
        else for (row in 0 until h) { buf.position(row * stride); buf.get(data, row * w, w) }
        val text = try {
            qr.decodeWithState(BinaryBitmap(HybridBinarizer(PlanarYUVLuminanceSource(data, w, h, 0, 0, w, h, false)))).text
        } catch (e: Exception) { null } finally { qr.reset() }
        if (text != null && text.startsWith(PairingInfo.PREFIX)) {
            found = true
            runOnUiThread { usePayload(text) }
        }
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
                runOnUiThread { hint.text = "${e.message}\nMake a new code on the laptop (it lasts 10 minutes) and scan again."; found = false; startCamera() }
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
