package com.wyra.assistant

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private val permissionRequestCode = 101
    private lateinit var statusText: TextView
    private lateinit var apiKeyInput: EditText

    private val screenCaptureLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK && result.data != null) {
                launchWyraService(
                    hasScreenCapture = true,
                    projectionResultCode = result.resultCode,
                    projectionData = result.data
                )
            } else {
                Toast.makeText(
                    this,
                    "Screen permission ivvaledhu — voice & controls matrame start chestunnam.",
                    Toast.LENGTH_SHORT
                ).show()
                launchWyraService(
                    hasScreenCapture = false,
                    projectionResultCode = Activity.RESULT_CANCELED,
                    projectionData = null
                )
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val prefs = getSharedPreferences("wyra_prefs", MODE_PRIVATE)
        val savedKey = prefs.getString("gemini_api_key", "") ?: ""

        val rootLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 80, 48, 48)
        }

        val titleView = TextView(this).apply {
            text = "Wyra Voice + Apps + Brightness + Screen"
            textSize = 22f
        }

        apiKeyInput = EditText(this).apply {
            hint = "Enter Gemini API Key"
            setText(savedKey)
        }

        val saveBtn = Button(this).apply {
            text = "Save API Key"
            setOnClickListener {
                val key = apiKeyInput.text.toString().trim()
                if (key.isEmpty()) {
                    Toast.makeText(this@MainActivity, "API Key enter cheyyandi", Toast.LENGTH_SHORT).show()
                } else {
                    prefs.edit().putString("gemini_api_key", key).apply()
                    Toast.makeText(this@MainActivity, "API Key saved!", Toast.LENGTH_SHORT).show()
                }
            }
        }

        val brightnessPermBtn = Button(this).apply {
            text = "Allow Brightness Control (Modify Settings)"
            setOnClickListener {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.System.canWrite(this@MainActivity)) {
                    val intent = Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS).apply {
                        data = Uri.parse("package:$packageName")
                    }
                    startActivity(intent)
                } else {
                    Toast.makeText(this@MainActivity, "Brightness permission already enabled!", Toast.LENGTH_SHORT).show()
                }
            }
        }

        val startBtn = Button(this).apply {
            text = "Start Wyra Full Assistant"
            setOnClickListener {
                val currentKey = prefs.getString("gemini_api_key", "") ?: ""
                if (currentKey.isEmpty()) {
                    Toast.makeText(this@MainActivity, "Mundhu Gemini API Key save cheyyandi", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                checkPermissionsThenRequestScreen()
            }
        }

        val stopBtn = Button(this).apply {
            text = "Stop Wyra Service"
            setOnClickListener {
                stopService(Intent(this@MainActivity, WyraForegroundService::class.java))
                statusText.text = "Status: Stopped"
            }
        }

        statusText = TextView(this).apply {
            text = "Status: Ready. Try 'Hello Wyra, open Instagram', 'brightness 80 percent', or 'flashlight on cheyyi'."
            setPadding(0, 32, 0, 0)
        }

        rootLayout.addView(titleView)
        rootLayout.addView(apiKeyInput)
        rootLayout.addView(saveBtn)
        rootLayout.addView(brightnessPermBtn)
        rootLayout.addView(startBtn)
        rootLayout.addView(stopBtn)
        rootLayout.addView(statusText)

        setContentView(rootLayout)
    }

    private fun checkPermissionsThenRequestScreen() {
        val neededPermissions = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            neededPermissions.add(Manifest.permission.RECORD_AUDIO)
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            != PackageManager.PERMISSION_GRANTED
        ) {
            neededPermissions.add(Manifest.permission.CAMERA)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            neededPermissions.add(Manifest.permission.POST_NOTIFICATIONS)
        }

        if (neededPermissions.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, neededPermissions.toTypedArray(), permissionRequestCode)
        } else {
            requestScreenCaptureConsent()
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == permissionRequestCode) {
            val audioGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
            if (audioGranted) {
                requestScreenCaptureConsent()
            } else {
                Toast.makeText(this, "Mic permission lekunda voice work avvadhu", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun requestScreenCaptureConsent() {
        val projectionManager =
            getSystemService(MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
        if (projectionManager == null) {
            launchWyraService(false, Activity.RESULT_CANCELED, null)
            return
        }
        screenCaptureLauncher.launch(projectionManager.createScreenCaptureIntent())
    }

    private fun launchWyraService(
        hasScreenCapture: Boolean,
        projectionResultCode: Int,
        projectionData: Intent?
    ) {
        val serviceIntent = Intent(this, WyraForegroundService::class.java).apply {
            putExtra(WyraForegroundService.EXTRA_HAS_PROJECTION, hasScreenCapture)
            putExtra(WyraForegroundService.EXTRA_PROJECTION_RESULT_CODE, projectionResultCode)
            if (hasScreenCapture && projectionData != null) {
                putExtra(WyraForegroundService.EXTRA_PROJECTION_DATA, projectionData)
            }
        }
        ContextCompat.startForegroundService(this, serviceIntent)
        statusText.text = if (hasScreenCapture) {
            "Status: Active (Voice + Apps + Brightness + Screen). Say 'Hello Wyra' anytime!"
        } else {
            "Status: Active (Voice + Apps + Brightness). Say 'Hello Wyra' anytime!"
        }
    }
}
