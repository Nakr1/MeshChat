package ru.sibsiu.meshchat.ui

import android.graphics.Bitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import ru.sibsiu.meshchat.crypto.Identity
import ru.sibsiu.meshchat.protocol.Base64Url

object Qr {

    fun generate(text: String, sizePx: Int = 640): ImageBitmap? = try {
        val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, sizePx, sizePx)
        val pixels = IntArray(sizePx * sizePx)
        val black = 0xFF000000.toInt()
        val white = 0xFFFFFFFF.toInt()
        for (y in 0 until sizePx) {
            val row = y * sizePx
            for (x in 0 until sizePx) {
                pixels[row + x] = if (matrix.get(x, y)) black else white
            }
        }
        Bitmap.createBitmap(pixels, sizePx, sizePx, Bitmap.Config.ARGB_8888).asImageBitmap()
    } catch (e: Exception) {
        null
    }

    fun fingerprint(base64Key: String): String = try {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(Base64Url.decode(base64Key))
        digest.take(8).joinToString(":") { "%02X".format(it) }
    } catch (e: Exception) {
        "—"
    }
}
