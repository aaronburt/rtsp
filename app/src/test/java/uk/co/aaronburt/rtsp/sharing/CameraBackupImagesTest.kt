package uk.co.aaronburt.rtsp.sharing

import android.content.Context
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CameraBackupImagesTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    // Same size as a real backup page: a 850 character chunk plus the frame header.
    private val page = "RTSPBACKUP1:" + "a".repeat(64) + ":1:3:" + (0 until 850).map {
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"[(it * 7 + it / 5) % 64]
    }.joinToString("")

    private fun decode(bitmap: android.graphics.Bitmap): String {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return QRCodeReader().decode(
            BinaryBitmap(HybridBinarizer(RGBLuminanceSource(bitmap.width, bitmap.height, pixels))),
            mapOf(DecodeHintType.TRY_HARDER to true),
        ).text
    }

    @Test fun aCodeWithTheAppIconInTheMiddleStillDecodes() {
        val bitmap = CameraBackupImages.qrBitmap(page, context)
        try {
            assertEquals(page, decode(bitmap))
        } finally { bitmap.recycle() }
    }

    @Test fun theIconActuallyChangesTheCentreOfTheImage() {
        val plain = CameraBackupImages.qrBitmap(page)
        val branded = CameraBackupImages.qrBitmap(page, context)
        try {
            val c = plain.width / 2
            val changed = (-60..60 step 6).count { d -> plain.getPixel(c + d, c) != branded.getPixel(c + d, c) }
            assertNotEquals(0, changed)
            // The corners (finder patterns) must be untouched.
            assertEquals(plain.getPixel(60, 60), branded.getPixel(60, 60))
            assertEquals(Color.WHITE, branded.getPixel(2, 2))
        } finally { plain.recycle(); branded.recycle() }
    }
}
