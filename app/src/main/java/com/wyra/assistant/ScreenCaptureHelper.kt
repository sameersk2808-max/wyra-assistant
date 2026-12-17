package com.wyra.assistant

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.view.WindowManager
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

class ScreenCaptureHelper(
    private val context: Context,
    private val resultCode: Int,
    private val resultData: Intent
) {
    private val projectionManager =
        context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    suspend fun captureFrame(timeoutMs: Long = 2500L): Bitmap? {
        return withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { continuation ->
                val mainHandler = Handler(Looper.getMainLooper())
                var completed = false

                fun finishOnce(bitmap: Bitmap?) {
                    if (completed) return
                    completed = true
                    cleanup()
                    if (continuation.isActive) {
                        continuation.resume(bitmap)
                    }
                }

                continuation.invokeOnCancellation {
                    mainHandler.post { cleanup() }
                }

                mainHandler.post {
                    try {
                        val metrics = getScreenMetrics()
                        val width = metrics.widthPixels.coerceAtLeast(360)
                        val height = metrics.heightPixels.coerceAtLeast(640)
                        val density = metrics.densityDpi

                        val reader = ImageReader.newInstance(
                            width,
                            height,
                            PixelFormat.RGBA_8888,
                            2
                        )
                        imageReader = reader

                        val projection = projectionManager.getMediaProjection(resultCode, resultData)
                        if (projection == null) {
                            finishOnce(null)
                            return@post
                        }
                        mediaProjection = projection

                        projection.registerCallback(object : MediaProjection.Callback() {
                            override fun onStop() {
                                finishOnce(null)
                            }
                        }, mainHandler)

                        reader.setOnImageAvailableListener({ ir ->
                            if (completed) return@setOnImageAvailableListener
                            val image = try {
                                ir.acquireLatestImage()
                            } catch (_: Exception) {
                                null
                            } ?: return@setOnImageAvailableListener

                            try {
                                val plane = image.planes.firstOrNull() ?: run {
                                    finishOnce(null)
                                    return@setOnImageAvailableListener
                                }
                                val buffer = plane.buffer
                                val pixelStride = plane.pixelStride
                                val rowStride = plane.rowStride
                                val rowPadding = rowStride - pixelStride * width

                                val rawBitmap = Bitmap.createBitmap(
                                    width + rowPadding / pixelStride,
                                    height,
                                    Bitmap.Config.ARGB_8888
                                )
                                rawBitmap.copyPixelsFromBuffer(buffer)

                                val cropped = if (rowPadding > 0) {
                                    Bitmap.createBitmap(rawBitmap, 0, 0, width, height).also {
                                        if (it != rawBitmap) rawBitmap.recycle()
                                    }
                                } else {
                                    rawBitmap
                                }

                                val scaled = scaleDownIfNeeded(cropped, maxDimension = 1280)
                                finishOnce(scaled)
                            } catch (_: Exception) {
                                finishOnce(null)
                            } finally {
                                image.close()
                            }
                        }, mainHandler)

                        virtualDisplay = projection.createVirtualDisplay(
                            "WyraScreenCapture",
                            width,
                            height,
                            density,
                            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                            reader.surface,
                            null,
                            mainHandler
                        )
                    } catch (_: Exception) {
                        finishOnce(null)
                    }
                }
            }
        }
    }

    private fun scaleDownIfNeeded(source: Bitmap, maxDimension: Int): Bitmap {
        val w = source.width
        val h = source.height
        val largest = maxOf(w, h)
        if (largest <= maxDimension) return source

        val ratio = maxDimension.toFloat() / largest.toFloat()
        val targetW = (w * ratio).toInt().coerceAtLeast(1)
        val targetH = (h * ratio).toInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(source, targetW, targetH, true)
        if (scaled != source) {
            source.recycle()
        }
        return scaled
    }

    private fun getScreenMetrics(): DisplayMetrics {
        val metrics = DisplayMetrics()
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        @Suppress("DEPRECATION")
        wm?.defaultDisplay?.getRealMetrics(metrics)
        if (metrics.widthPixels == 0 || metrics.heightPixels == 0) {
            return context.resources.displayMetrics
        }
        return metrics
    }

    fun cleanup() {
        try {
            virtualDisplay?.release()
        } catch (_: Exception) {
        }
        virtualDisplay = null

        try {
            imageReader?.setOnImageAvailableListener(null, null)
            imageReader?.close()
        } catch (_: Exception) {
        }
        imageReader = null

        try {
            mediaProjection?.stop()
        } catch (_: Exception) {
        }
        mediaProjection = null
    }
}
