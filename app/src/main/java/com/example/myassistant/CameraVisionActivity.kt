package com.example.myassistant

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.SurfaceTexture
import android.hardware.Camera
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream

// "Show Me" / Live Camera Vision: captures one low-res frame and asks Maple to read it.
// No recording is saved to disk.
class CameraVisionActivity : ComponentActivity() {
    companion object {
        const val EXTRA_PROMPT = "prompt"
        @Volatile
        var resultListener: ((String) -> Unit)? = null
        private const val REQ_CAMERA = 431
    }

    private var camera: Camera? = null
    private var texture: SurfaceTexture? = null
    private var handled = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CAMERA), REQ_CAMERA)
        } else {
            capture()
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_CAMERA) return
        if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            capture()
        } else {
            finishWith("Camera permission is needed for Look at this.")
        }
    }

    @Suppress("DEPRECATION")
    private fun capture() {
        if (handled) return
        try {
            val cam = Camera.open() ?: run {
                finishWith("No camera found.")
                return
            }
            camera = cam
            val params = cam.parameters
            val best = params.supportedPictureSizes?.minByOrNull {
                kotlin.math.abs(it.width - 640) + kotlin.math.abs(it.height - 480)
            }
            if (best != null) params.setPictureSize(best.width, best.height)
            cam.parameters = params
            val tex = SurfaceTexture(0)
            texture = tex
            cam.setPreviewTexture(tex)
            cam.startPreview()
            cam.takePicture(null, null, Camera.PictureCallback { data, _ ->
                releaseCamera()
                if (data == null) {
                    finishWith("Camera capture failed.")
                    return@PictureCallback
                }
                lifecycleScope.launch {
                    val bmp = BitmapFactory.decodeByteArray(data, 0, data.size)
                    val scaled = if (bmp != null) {
                        val h = (640 * bmp.height / bmp.width.coerceAtLeast(1)).coerceAtLeast(1)
                        Bitmap.createScaledBitmap(bmp, 640, h, true)
                    } else null
                    val out = ByteArrayOutputStream()
                    (scaled ?: bmp)?.compress(Bitmap.CompressFormat.JPEG, 70, out)
                    val prompt = intent.getStringExtra(EXTRA_PROMPT).orEmpty().ifBlank {
                        "You are Maple Look at this vision. Describe what is in this camera image and answer " +
                            "the user's likely need. Read labels, receipts, bills, signs, or error screens. " +
                            "Translate menus or documents to English or Taglish when they are in another language. " +
                            "Keep it to 2 short sentences."
                    }
                    val reply = try {
                        if (scaled == null) {
                            "Could not read the camera image."
                        } else {
                            val (_, text) = RichMediaHelper.analyzeImageJpeg(
                                context = this@CameraVisionActivity,
                                jpegBytes = out.toByteArray(),
                                prompt = prompt
                            )
                            text
                        }
                    } catch (e: Exception) {
                        "Vision failed: ${e.message ?: "unknown error"}"
                    }
                    finishWith(reply)
                }
            })
        } catch (e: Exception) {
            releaseCamera()
            finishWith("Camera failed: ${e.message ?: "unknown error"}")
        }
    }

    @Suppress("DEPRECATION")
    private fun releaseCamera() {
        try {
            camera?.stopPreview()
        } catch (ignored: Exception) {
        }
        try {
            camera?.release()
        } catch (ignored: Exception) {
        }
        camera = null
        try {
            texture?.release()
        } catch (ignored: Exception) {
        }
        texture = null
    }

    private fun finishWith(text: String) {
        if (handled) return
        handled = true
        releaseCamera()
        try {
            Toast.makeText(this, text, Toast.LENGTH_LONG).show()
            resultListener?.invoke(text)
        } catch (ignored: Exception) {
        }
        finish()
    }

    override fun onDestroy() {
        releaseCamera()
        super.onDestroy()
    }
}
