package com.wyra.assistant

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.AlarmClock
import android.provider.Settings
import java.util.Locale
import java.util.regex.Pattern

class PhoneControlHelper(private val context: Context) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    @Volatile
    private var isFlashlightOn = false

    private val torchCallback = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
            super.onTorchModeChanged(cameraId, enabled)
            if (cameraId == findFlashCameraId()) {
                isFlashlightOn = enabled
            }
        }
    }

    init {
        try {
            cameraManager?.registerTorchCallback(torchCallback, mainHandler)
        } catch (_: Exception) {
        }
    }

    fun release() {
        try {
            cameraManager?.unregisterTorchCallback(torchCallback)
        } catch (_: Exception) {
        }
    }

    fun handleDeviceCommand(rawCommand: String): String? {
        val lower = rawCommand.lowercase(Locale.ROOT).trim()
        if (lower.isBlank()) return null

        if (containsAny(lower, listOf("flashlight", "flash light", "torch", "flash"))) {
            val turnOff = containsAny(
                lower,
                listOf("off", "stop", "close", "bandh", "apey", "aapey", "aapu", "cheyyaku")
            ) && !containsAny(lower, listOf("on cheyyi", "on chey", "turn on"))

            val turnOn = containsAny(
                lower,
                listOf("on", "start", "open", "veyyi", "veyi", "veliginchu")
            ) && !turnOff

            return when {
                turnOff -> setFlashlight(false)
                turnOn -> setFlashlight(true)
                else -> setFlashlight(!isFlashlightOn)
            }
        }

        if (containsAny(lower, listOf("brightness", "bright", "screen light", "velugu"))) {
            if (containsAny(lower, listOf("max", "maximum", "full", "hundred", "100"))) {
                return setBrightnessPercent(100)
            }
            if (containsAny(lower, listOf("min", "minimum", "low", "dim", "thakkuva", "takkuva"))) {
                val pct = extractPercent(lower) ?: 15
                return setBrightnessPercent(pct)
            }
            val percent = extractPercent(lower)
            if (percent != null) {
                return setBrightnessPercent(percent)
            }
            if (containsAny(lower, listOf("up", "increase", "raise", "penchu", "ekkuva", "high"))) {
                return adjustBrightness(deltaPercent = 20)
            }
            if (containsAny(lower, listOf("down", "decrease", "lower", "tagginchu", "thakkuva", "takkuva", "low"))) {
                return adjustBrightness(deltaPercent = -20)
            }
        }

        if (containsAny(lower, listOf("volume", "sound", "audio", "ringer", "ringtone", "media"))) {
            val streamType = when {
                containsAny(lower, listOf("ring", "ringtone", "call", "ringer")) -> AudioManager.STREAM_RING
                containsAny(lower, listOf("alarm")) -> AudioManager.STREAM_ALARM
                else -> AudioManager.STREAM_MUSIC
            }

            if (containsAny(lower, listOf("mute", "silent", "zero", "0"))) {
                return setVolumePercent(streamType, 0)
            }
            if (containsAny(lower, listOf("max", "maximum", "full", "hundred", "100"))) {
                return setVolumePercent(streamType, 100)
            }

            val percent = extractPercent(lower)
            if (percent != null) {
                return setVolumePercent(streamType, percent)
            }

            if (containsAny(lower, listOf("up", "increase", "raise", "louder", "penchu", "ekkuva", "high"))) {
                return adjustVolume(streamType, direction = 1, steps = 2)
            }
            if (containsAny(lower, listOf("down", "decrease", "lower", "quieter", "tagginchu", "thakkuva", "takkuva", "low"))) {
                return adjustVolume(streamType, direction = -1, steps = 2)
            }
        }

        if (containsAny(lower, listOf("alarm"))) {
            val parsedTime = parseAlarmTime(lower)
            if (parsedTime != null) {
                val (hour24, minute) = parsedTime
                val label = extractAlarmLabel(lower) ?: "Wyra Alarm"
                return setAlarm(hour24, minute, label)
            }
            return "Alarm time clear ga cheppandi, udaharanaku 7 AM ki alarm pettu ani cheppandi."
        }

        val appTarget = extractAppTarget(lower)
        if (appTarget != null) {
            return openInstalledApp(appTarget)
        }

        return null
    }

    private fun canWriteSettings(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Settings.System.canWrite(context)
        } else {
            true
        }
    }

    private fun promptWriteSettingsPermission(): String {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val intent = Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS).apply {
                    data = Uri.parse("package:${context.packageName}")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            }
            "Brightness marchadaniki Modify System Settings permission allow cheyyandi."
        } catch (_: Exception) {
            "Settings lo Wyra AI ki Modify System Settings permission ivvandi."
        }
    }

    private fun getCurrentBrightnessPercent(): Int {
        return try {
            val raw = Settings.System.getInt(
                context.contentResolver,
                Settings.System.SCREEN_BRIGHTNESS,
                128
            )
            ((raw * 100.0) / 255.0).toInt().coerceIn(0, 100)
        } catch (_: Exception) {
            50
        }
    }

    private fun adjustBrightness(deltaPercent: Int): String {
        if (!canWriteSettings()) {
            return promptWriteSettingsPermission()
        }
        val currentPercent = getCurrentBrightnessPercent()
        val targetPercent = (currentPercent + deltaPercent).coerceIn(5, 100)
        return setBrightnessPercent(targetPercent)
    }

    private fun setBrightnessPercent(percent: Int): String {
        if (!canWriteSettings()) {
            return promptWriteSettingsPermission()
        }
        return try {
            val clamped = percent.coerceIn(1, 100)
            val brightnessValue = ((clamped / 100.0) * 255.0).toInt().coerceIn(1, 255)
            Settings.System.putInt(
                context.contentResolver,
                Settings.System.SCREEN_BRIGHTNESS_MODE,
                Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
            )
            Settings.System.putInt(
                context.contentResolver,
                Settings.System.SCREEN_BRIGHTNESS,
                brightnessValue
            )
            "Brightness $clamped percent ki set chesanu."
        } catch (_: SecurityException) {
            promptWriteSettingsPermission()
        } catch (_: Exception) {
            "Brightness change cheyadam lo problem vacchindhi."
        }
    }

    private fun extractAppTarget(lower: String): String? {
        val openMatch = Pattern.compile("\\b(?:open|launch|start|teravandi|teruvu|open cheyyi|open chey)\\s+([a-z0-9 ._+&-]{1,40})$")
            .matcher(lower)
        if (openMatch.find()) {
            val candidate = openMatch.group(1)?.trim().orEmpty()
            if (candidate.isNotBlank() &&
                !containsAny(candidate, listOf("flashlight", "flash light", "torch", "volume", "alarm", "brightness"))
            ) {
                return candidate
            }
        }

        val teluguMatch = Pattern.compile("\\b([a-z0-9 ._+&-]{1,40})\\s+(?:open cheyyi|open chey|app open cheyyi|app open chey)\\b")
            .matcher(lower)
        if (teluguMatch.find()) {
            val candidate = teluguMatch.group(1)?.trim().orEmpty()
            if (candidate.isNotBlank() &&
                !containsAny(candidate, listOf("flashlight", "flash light", "torch", "volume", "alarm", "brightness"))
            ) {
                return candidate
            }
        }

        return null
    }

    private fun openInstalledApp(query: String): String {
        val normalizedQuery = query.lowercase(Locale.ROOT)
            .replace(Regex("\\b(app|application|please|cheyyi|chey)\\b"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

        if (normalizedQuery.isBlank()) {
            return "Ye app open cheyyalo peru cheppandi."
        }

        val aliases = mapOf(
            "insta" to "instagram",
            "ig" to "instagram",
            "yt" to "youtube",
            "wa" to "whatsapp",
            "whats app" to "whatsapp",
            "gpay" to "google pay",
            "phonepe" to "phonepe",
            "chrome" to "chrome",
            "maps" to "maps",
            "camera" to "camera",
            "settings" to "settings",
            "gallery" to "photos",
            "photos" to "photos",
            "spotify" to "spotify",
            "netflix" to "netflix"
        )

        val searchTerm = aliases[normalizedQuery] ?: normalizedQuery

        return try {
            val pm = context.packageManager
            val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            }

            val resolveInfos = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(mainIntent, PackageManager.ResolveInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(mainIntent, 0)
            }

            var bestMatchLabel: String? = null
            var bestMatchIntent: Intent? = null
            var bestScore = 0

            for (info in resolveInfos) {
                val label = info.loadLabel(pm)?.toString()?.trim().orEmpty()
                val pkgName = info.activityInfo?.packageName?.lowercase(Locale.ROOT).orEmpty()
                val lowerLabel = label.lowercase(Locale.ROOT)

                if (label.isBlank() || pkgName.isBlank()) continue

                val score = when {
                    lowerLabel == searchTerm || pkgName == searchTerm -> 100
                    lowerLabel.startsWith(searchTerm) -> 80
                    lowerLabel.contains(searchTerm) -> 60
                    pkgName.contains(searchTerm.replace(" ", "")) -> 50
                    else -> 0
                }

                if (score > bestScore) {
                    val launchIntent = pm.getLaunchIntentForPackage(info.activityInfo.packageName)
                    if (launchIntent != null) {
                        bestScore = score
                        bestMatchLabel = label
                        bestMatchIntent = launchIntent.apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                    }
                }
            }

            if (bestMatchIntent != null && bestMatchLabel != null) {
                context.startActivity(bestMatchIntent)
                "$bestMatchLabel open chestunnanu."
            } else {
                "Phone lo $query app dorakaledhu."
            }
        } catch (_: Exception) {
            "$query app open cheyadam lo problem vacchindhi."
        }
    }

    private fun setFlashlight(enabled: Boolean): String {
        val camId = findFlashCameraId()
            ?: return "Ee phone lo flashlight camera dorakaledhu."

        return try {
            cameraManager?.setTorchMode(camId, enabled)
            isFlashlightOn = enabled
            if (enabled) {
                "Flashlight on chesanu."
            } else {
                "Flashlight off chesanu."
            }
        } catch (_: SecurityException) {
            "Flashlight ki camera permission ivvandi."
        } catch (_: Exception) {
            "Flashlight marchadam lo problem vacchindhi."
        }
    }

    private fun findFlashCameraId(): String? {
        val cm = cameraManager ?: return null
        return try {
            for (id in cm.cameraIdList) {
                val chars = cm.getCameraCharacteristics(id)
                val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                val facing = chars.get(CameraCharacteristics.LENS_FACING)
                if (hasFlash && facing == CameraCharacteristics.LENS_FACING_BACK) {
                    return id
                }
            }
            cm.cameraIdList.firstOrNull { id ->
                cm.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun adjustVolume(streamType: Int, direction: Int, steps: Int): String {
        val am = audioManager ?: return "Volume control access dorakaledhu."
        return try {
            val maxVol = am.getStreamMaxVolume(streamType).coerceAtLeast(1)
            val currentVol = am.getStreamVolume(streamType)
            val delta = if (direction >= 0) steps else -steps
            val targetVol = (currentVol + delta).coerceIn(0, maxVol)
            am.setStreamVolume(streamType, targetVol, AudioManager.FLAG_SHOW_UI)
            val percent = ((targetVol * 100.0) / maxVol).toInt()
            if (direction >= 0) {
                "Volume penchanu, ippudu $percent percent undhi."
            } else {
                "Volume tagginchanu, ippudu $percent percent undhi."
            }
        } catch (_: Exception) {
            "Volume change cheyadam lo problem vacchindhi."
        }
    }

    private fun setVolumePercent(streamType: Int, percent: Int): String {
        val am = audioManager ?: return "Volume control access dorakaledhu."
        return try {
            val clampedPercent = percent.coerceIn(0, 100)
            val maxVol = am.getStreamMaxVolume(streamType).coerceAtLeast(1)
            val targetVol = ((clampedPercent / 100.0) * maxVol).toInt().coerceIn(0, maxVol)
            am.setStreamVolume(streamType, targetVol, AudioManager.FLAG_SHOW_UI)
            "Volume $clampedPercent percent ki set chesanu."
        } catch (_: Exception) {
            "Volume set cheyadam lo problem vacchindhi."
        }
    }

    private fun setAlarm(hour24: Int, minute: Int, label: String): String {
        return try {
            val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                putExtra(AlarmClock.EXTRA_HOUR, hour24)
                putExtra(AlarmClock.EXTRA_MINUTES, minute)
                putExtra(AlarmClock.EXTRA_MESSAGE, label)
                putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val resolved = intent.resolveActivity(context.packageManager)
            if (resolved != null) {
                context.startActivity(intent)
                val formatted = format12Hour(hour24, minute)
                "$formatted ki alarm set chestunnanu."
            } else {
                "Phone lo alarm app dorakaledhu."
            }
        } catch (_: Exception) {
            "Alarm set cheyadam lo problem vacchindhi."
        }
    }

    private fun parseAlarmTime(text: String): Pair<Int, Int>? {
        val pattern = Pattern.compile("\\b(\\d{1,2})(?::(\\d{2}))?\\s*(a\\.?m\\.?|p\\.?m\\.?)?\\b")
        val matcher = pattern.matcher(text)
        while (matcher.find()) {
            val rawHour = matcher.group(1)?.toIntOrNull() ?: continue
            val rawMin = matcher.group(2)?.toIntOrNull() ?: 0
            val amPm = matcher.group(3)?.replace(".", "")?.lowercase(Locale.ROOT)

            if (rawHour > 23 || rawMin !in 0..59) continue

            var hour24 = rawHour
            if (amPm == "pm" && hour24 < 12) {
                hour24 += 12
            } else if (amPm == "am" && hour24 == 12) {
                hour24 = 0
            } else if (amPm == null && rawHour in 1..11) {
                if (containsAny(text, listOf("night", "evening", "ratri", "sayantram", "pm"))) {
                    hour24 += 12
                } else if (containsAny(text, listOf("morning", "poddu", "udayam", "am"))) {
                    if (rawHour == 12) hour24 = 0
                }
            }

            if (hour24 in 0..23) {
                return Pair(hour24, rawMin)
            }
        }
        return null
    }

    private fun extractAlarmLabel(text: String): String? {
        val forMatch = Pattern.compile("\\bfor\\s+([a-z0-9 ]{2,25})$").matcher(text)
        if (forMatch.find()) {
            val candidate = forMatch.group(1)?.trim()
            if (!candidate.isNullOrBlank()) return candidate
        }
        val kiMatch = Pattern.compile("\\b([a-z0-9 ]{2,25})\\s+ki\\s+alarm\\b").matcher(text)
        if (kiMatch.find()) {
            val candidate = kiMatch.group(1)?.trim()
            if (!candidate.isNullOrBlank() && !candidate.matches(Regex("^\\d{1,2}(:\\d{2})?(\\s*(am|pm))?$"))) {
                return candidate
            }
        }
        return null
    }

    private fun extractPercent(text: String): Int? {
        val percentMatch = Pattern.compile("\\b(\\d{1,3})\\s*(?:%|percent|శాతం)\\b").matcher(text)
        if (percentMatch.find()) {
            val value = percentMatch.group(1)?.toIntOrNull()
            if (value != null && value in 0..100) return value
        }
        return null
    }

    private fun format12Hour(hour24: Int, minute: Int): String {
        val period = if (hour24 >= 12) "PM" else "AM"
        val hour12 = when {
            hour24 == 0 -> 12
            hour24 > 12 -> hour24 - 12
            else -> hour24
        }
        val minStr = minute.toString().padStart(2, '0')
        return if (minute == 0) "$hour12 $period" else "$hour12:$minStr $period"
    }

    private fun containsAny(text: String, keywords: List<String>): Boolean {
        return keywords.any { text.contains(it) }
    }
}
