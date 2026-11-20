package app.clahome.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import app.clahome.ui.theme.px
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.WriterException
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/** QR encoding for the Send-to-CLA setup code. Pure, so it can be tested by decoding the result. */
internal object Qr {
    /** Light border around the code, in modules (the QR spec asks for 4). */
    const val QUIET_ZONE = 4

    /** The module matrix for [text] (no quiet zone), or null if it can't be encoded. Never logs [text]. */
    fun encode(text: String): BitMatrix? = try {
        QRCodeWriter().encode(
            text,
            BarcodeFormat.QR_CODE,
            0,
            0,
            mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.MARGIN to 0, EncodeHintType.CHARACTER_SET to "UTF-8"),
        )
    } catch (_: WriterException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }
}

/**
 * Draws [text] as a QR code, dark modules on a white square with the quiet zone, [sizePx] square.
 * The text is a secret (the ntfy publish URL): it is only ever drawn as
 * modules here, never as text, and never logged.
 */
@Composable
fun QrCode(text: String, sizePx: Int, modifier: Modifier = Modifier) {
    // A short URL encodes in a few milliseconds, once per reveal.
    val matrix = remember(text) { Qr.encode(text) }
    Box(
        modifier.size(sizePx.px).drawBehind {
            drawRoundRect(Color.White, cornerRadius = CornerRadius(16f))
            val m = matrix ?: return@drawBehind
            val modules = m.width + 2 * Qr.QUIET_ZONE
            val cell = size.width / modules
            for (y in 0 until m.height) {
                var x = 0
                while (x < m.width) {
                    if (!m[x, y]) {
                        x++
                        continue
                    }
                    // One rect per horizontal run of dark modules.
                    val start = x
                    while (x < m.width && m[x, y]) x++
                    drawRect(
                        Color.Black,
                        topLeft = Offset((start + Qr.QUIET_ZONE) * cell, (y + Qr.QUIET_ZONE) * cell),
                        size = Size((x - start) * cell + 0.5f, cell + 0.5f),
                    )
                }
            }
        },
    )
}
