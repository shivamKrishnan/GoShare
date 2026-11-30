package com.goshare.app.utils

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import java.io.InputStream

/**
 * Utility to decode QR codes from photos, screenshots, or bitmaps.
 */
object QrCodeImageDecoder {

    private const val TAG = "QrCodeImageDecoder"

    /**
     * Decodes a QR code string from an image Uri (photo/screenshot).
     */
    fun decodeQrFromUri(context: Context, uri: Uri): String? {
        return try {
            val inputStream: InputStream? = context.contentResolver.openInputStream(uri)
            val bitmap = inputStream?.use { BitmapFactory.decodeStream(it) } ?: return null
            decodeQrFromBitmap(bitmap)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to decode image from uri: $uri", e)
            null
        }
    }

    /**
     * Attempts to decode QR code from a Bitmap using both HybridBinarizer and GlobalHistogramBinarizer.
     * Also tries downscaling if the screenshot is very large (e.g. 1080p, 1440p).
     */
    fun decodeQrFromBitmap(bitmap: Bitmap): String? {
        // 1. Try original resolution
        val result = tryDecode(bitmap)
        if (result != null) return result

        // 2. If it is a large screenshot, downscale slightly to reduce high-DPI noise
        val maxDim = maxOf(bitmap.width, bitmap.height)
        if (maxDim > 1200) {
            val scale = 1200f / maxDim
            val scaledBitmap = Bitmap.createScaledBitmap(
                bitmap,
                (bitmap.width * scale).toInt(),
                (bitmap.height * scale).toInt(),
                true
            )
            val scaledResult = tryDecode(scaledBitmap)
            if (scaledResult != null) return scaledResult
        }

        return null
    }

    private fun tryDecode(bitmap: Bitmap): String? {
        val width = bitmap.width
        val height = bitmap.height
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)

        val source = RGBLuminanceSource(width, height, pixels)
        val hints = mapOf(
            DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
            DecodeHintType.TRY_HARDER to java.lang.Boolean.TRUE,
            DecodeHintType.CHARACTER_SET to "UTF-8"
        )
        val reader = MultiFormatReader()

        // Attempt 1: HybridBinarizer
        try {
            val binaryBitmap = BinaryBitmap(HybridBinarizer(source))
            val res = reader.decode(binaryBitmap, hints)
            if (res?.text != null) return res.text
        } catch (_: Exception) {
        }

        // Attempt 2: GlobalHistogramBinarizer (helpful for low contrast or flat screenshots)
        try {
            val binaryBitmap = BinaryBitmap(GlobalHistogramBinarizer(source))
            val res = reader.decode(binaryBitmap, hints)
            if (res?.text != null) return res.text
        } catch (_: Exception) {
        }

        // Attempt 3: Inverted luminance (for dark mode screenshots where QR code might be white-on-dark)
        try {
            val invertedSource = source.invert()
            val binaryBitmap = BinaryBitmap(HybridBinarizer(invertedSource))
            val res = reader.decode(binaryBitmap, hints)
            if (res?.text != null) return res.text
        } catch (_: Exception) {
        }

        return null
    }
}
