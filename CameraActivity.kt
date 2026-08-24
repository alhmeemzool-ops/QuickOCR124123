package com.hamam.quickocr

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.textview.MaterialTextView
import com.googlecode.tesseract.android.TessBaseAPI
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class CameraActivity : ComponentActivity() {
    private lateinit var preview: PreviewView
    private lateinit var status: MaterialTextView
    private lateinit var progress: LinearProgressIndicator
    private lateinit var imageCapture: ImageCapture
    private lateinit var cameraExecutor: ExecutorService
    private var captureStarted = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_camera)
        preview = findViewById(R.id.preview)
        status = findViewById(R.id.status)
        progress = findViewById(R.id.progress)
        cameraExecutor = Executors.newSingleThreadExecutor()

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CAMERA), 10)
        } else startCamera()
    }

    override fun onRequestPermissionsResult(r: Int, p: Array<String>, g: IntArray) {
        super.onRequestPermissionsResult(r, p, g)
        if (r == 10 && g.isNotEmpty() && g[0] == PackageManager.PERMISSION_GRANTED) startCamera()
        else {
            Toast.makeText(this, "يجب السماح بالكاميرا", Toast.LENGTH_LONG).show()
            finish()
        }
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()
            val previewUseCase = androidx.camera.core.Preview.Builder().build()
            previewUseCase.surfaceProvider = preview.surfaceProvider
            imageCapture = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .build()
            provider.unbindAll()
            provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, previewUseCase, imageCapture)
            if (!captureStarted) {
                captureStarted = true
                preview.postDelayed({ takePhoto() }, 900)
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun takePhoto() {
        status.text = "جاري التقاط الصورة..."
        progress.progress = 35
        val photoFile = File(cacheDir, "ocr_photo.jpg")
        val output = ImageCapture.OutputFileOptions.Builder(photoFile).build()
        imageCapture.takePicture(output, cameraExecutor, object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(result: ImageCapture.OutputFileResults) {
                val bitmap = BitmapFactory.decodeFile(photoFile.absolutePath)
                runOnUiThread { status.text = "جاري استخراج الرقم..."; progress.progress = 55 }
                if (bitmap != null) cameraExecutor.execute { recognize(bitmap) }
                else runOnUiThread {
                    Toast.makeText(this@CameraActivity, "تعذر قراءة الصورة", Toast.LENGTH_SHORT).show()
                    finish()
                }
            }

            override fun onError(exception: ImageCaptureException) {
                runOnUiThread {
                    Toast.makeText(this@CameraActivity, "تعذر التقاط الصورة", Toast.LENGTH_SHORT).show()
                    finish()
                }
            }
        })
    }

    private fun recognize(bitmap: Bitmap) {
        try {
            val dataDir = File(filesDir, "tessdata")
            if (!dataDir.exists()) dataDir.mkdirs()
            copyAssetIfMissing(dataDir, "ara.traineddata")
            copyAssetIfMissing(dataDir, "eng.traineddata")

            val tess = TessBaseAPI()
            tess.init(filesDir.absolutePath, "ara+eng", TessBaseAPI.OEM_LSTM_ONLY)
            tess.setPageSegMode(TessBaseAPI.PageSegMode.PSM_SINGLE_BLOCK)
            tess.setVariable(
                "tessedit_char_whitelist",
                "0123456789٠١٢٣٤٥٦٧٨٩"
            )
            tess.setVariable("classify_bln_numeric_mode", "1")
            tess.setVariable("preserve_interword_spaces", "0")
            tess.setImage(bitmap)

            val raw = tess.getUTF8Text().orEmpty()
            tess.recycle()
            bitmap.recycle()

            val number = extractNumber(raw)
            if (number.isBlank()) {
                runOnUiThread {
                    progress.progress = 100
                    Toast.makeText(this, "لم يتم العثور على رقم", Toast.LENGTH_SHORT).show()
                    finish()
                }
                return
            }

            // Always keep the clipboard populated as the fallback path.
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("Quick OCR", number))

            VolumeAccessibilityService.deliverOcrResult(number)

            runOnUiThread {
                progress.progress = 100
                status.text = "تم التعرف على: $number"
                Toast.makeText(this, "تم نسخ الرقم ✓", Toast.LENGTH_SHORT).show()
                preview.postDelayed({ finish() }, 180)
            }
        } catch (e: Exception) {
            runOnUiThread {
                Toast.makeText(this, "خطأ OCR: ${e.message}", Toast.LENGTH_LONG).show()
                finish()
            }
        }
    }

    private fun extractNumber(raw: String): String {
        val normalized = buildString(raw.length) {
            raw.forEach { ch ->
                append(
                    when (ch) {
                        '٠' -> '0'
                        '١' -> '1'
                        '٢' -> '2'
                        '٣' -> '3'
                        '٤' -> '4'
                        '٥' -> '5'
                        '٦' -> '6'
                        '٧' -> '7'
                        '٨' -> '8'
                        '٩' -> '9'
                        else -> ch
                    }
                )
            }
        }
        // Select the longest numeric run from the OCR result.
        return Regex("[0-9]+").findAll(normalized).maxByOrNull { it.value.length }?.value.orEmpty()
    }

    private fun copyAssetIfMissing(dataDir: File, name: String) {
        val target = File(dataDir, name)
        if (!target.exists()) {
            assets.open("tessdata/$name").use { input ->
                FileOutputStream(target).use { output -> input.copyTo(output) }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        cameraExecutor.shutdown()
    }
}
