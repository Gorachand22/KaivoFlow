package com.kaivoflow.feature.browser.engine

import android.graphics.Bitmap
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/** QR codes on the phone itself (ZXing, offline): make one for a page, read one from a photo. */
internal object QrCodes {

    fun encode(text: String, size: Int = 720, dark: Int = 0xFF000000.toInt(), light: Int = 0xFFFFFFFF.toInt()): Bitmap? = runCatching {
        val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 1, EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.CHARACTER_SET to "UTF-8"))
        val pixels = IntArray(size * size) { i -> if (matrix.get(i % size, i / size)) dark else light }
        Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
    }.getOrNull()

    /** Reads any QR (or other barcode) in [bitmap], trying smaller copies too because big photos decode badly. */
    fun decode(bitmap: Bitmap): String? {
        val reader = MultiFormatReader().apply { setHints(mapOf(DecodeHintType.TRY_HARDER to true, DecodeHintType.POSSIBLE_FORMATS to BarcodeFormat.entries.toList())) }
        val sizes = listOf(1400, 900, 2000, 600)
        for (max in sizes) {
            val scaled = scale(bitmap, max)
            val result = runCatching {
                val w = scaled.width; val h = scaled.height
                val px = IntArray(w * h).also { scaled.getPixels(it, 0, w, 0, 0, w, h) }
                reader.decodeWithState(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(w, h, px)))).text
            }.getOrNull()
            reader.reset()
            if (!result.isNullOrBlank()) return result
        }
        return null
    }

    private fun scale(b: Bitmap, max: Int): Bitmap {
        val longest = maxOf(b.width, b.height)
        if (longest <= max) return b
        val f = max.toFloat() / longest
        return Bitmap.createScaledBitmap(b, (b.width * f).toInt().coerceAtLeast(1), (b.height * f).toInt().coerceAtLeast(1), true)
    }
}
