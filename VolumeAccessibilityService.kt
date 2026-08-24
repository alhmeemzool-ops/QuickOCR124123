package com.hamam.quickocr

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityEvent
import android.widget.Toast
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.content.Intent
import kotlin.math.sqrt

/**
 * Background trigger service.
 * A strong shake opens CameraActivity above the current app.
 * After OCR, the result is pasted into the currently focused field when possible.
 */
class VolumeAccessibilityService : AccessibilityService(), SensorEventListener {
    private lateinit var sensorManager: SensorManager
    private val handler = Handler(Looper.getMainLooper())

    private var lastShakeAt = 0L
    private var shakeCount = 0
    private var lastStrongAt = 0L
    private val shakeWindowMs = 900L
    private val cooldownMs = 2500L
    private val strongThreshold = 17.5f

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { sensor ->
            sensorManager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME)
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // The focused input is looked up again after the camera closes, so it remains
        // valid even if the original node became stale while CameraActivity was open.
    }

    override fun onInterrupt() = Unit

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_ACCELEROMETER) return

        val x = event.values[0]
        val y = event.values[1]
        val z = event.values[2]
        val magnitude = sqrt(x * x + y * y + z * z)
        val now = android.os.SystemClock.elapsedRealtime()

        if (magnitude < strongThreshold) return
        if (now - lastStrongAt < 180L) return // debounce one physical shake
        lastStrongAt = now

        if (now - lastShakeAt > shakeWindowMs) shakeCount = 0
        lastShakeAt = now
        shakeCount++

        if (shakeCount >= 2 && now - lastLaunchAt >= cooldownMs) {
            shakeCount = 0
            lastLaunchAt = now
            openCamera()
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun openCamera() {
        val intent = Intent(this, CameraActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
        startActivity(intent)
    }

    private fun pasteIntoFocusedField(text: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
        val editable = focused.isEditable
        if (!editable) return false

        val pasted = focused.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        return pasted
    }

    private fun copyToClipboard(text: String) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("Quick OCR", text))
    }

    private fun deliverResult(text: String) {
        copyToClipboard(text)
        // CameraActivity has just finished; wait briefly for the previous app/window to regain focus.
        handler.postDelayed({
            val pasted = pasteIntoFocusedField(text)
            if (!pasted) {
                // Clipboard is already populated, so the user can paste manually.
                Toast.makeText(this, "تم نسخ الرقم — جاهز للصق", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "تم لصق الرقم ✓", Toast.LENGTH_SHORT).show()
            }
        }, 450L)
    }

    override fun onDestroy() {
        if (::sensorManager.isInitialized) sensorManager.unregisterListener(this)
        handler.removeCallbacksAndMessages(null)
        if (instance === this) instance = null
        super.onDestroy()
    }

    companion object {
        @Volatile private var instance: VolumeAccessibilityService? = null
        @Volatile private var lastLaunchAt = 0L

        fun deliverOcrResult(text: String) {
            instance?.deliverResult(text)
        }

        fun isRunning(): Boolean = instance != null
    }
}
