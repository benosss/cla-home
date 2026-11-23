package app.clahome.ui.theme

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.unit.dp

/** Line icons on a 24-unit grid, stroke 2, round caps (Lucide geometry, drawn as vectors, no assets). */
object Icons {
    private fun icon(name: String, build: IconBuilder.() -> Unit): ImageVector {
        val b = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
        IconBuilder(b).build()
        return b.build()
    }

    class IconBuilder(private val b: ImageVector.Builder) {
        fun path(d: String, fill: Boolean = false) {
            b.addPath(
                pathData = addPathNodes(d),
                fill = if (fill) SolidColor(Color.White) else null,
                stroke = if (fill) null else SolidColor(Color.White),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
        }

        fun circle(cx: Float, cy: Float, r: Float, fill: Boolean = false) =
            path("M${cx - r},${cy}a$r,$r 0 1,0 ${2 * r},0a$r,$r 0 1,0 ${-2 * r},0", fill)

        fun rect(x: Float, y: Float, w: Float, h: Float, rx: Float = 0f, fill: Boolean = false) = if (rx == 0f) {
            path("M$x,${y}h${w}v${h}h${-w}z", fill)
        } else {
            path(
                "M${x + rx},${y}h${w - 2 * rx}a$rx,$rx 0 0 1 $rx,${rx}v${h - 2 * rx}a$rx,$rx 0 0 1 ${-rx},${rx}" +
                    "h${-(w - 2 * rx)}a$rx,$rx 0 0 1 ${-rx},${-rx}v${-(h - 2 * rx)}a$rx,$rx 0 0 1 $rx,${-rx}z",
                fill,
            )
        }
    }

    val Home = icon("home") { path("m3 9 9-7 9 7v11a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2z"); path("M9 22V12h6v10") }
    val Music = icon("music") { path("M9 18V5l12-2v13"); circle(6f, 18f, 3f); circle(18f, 16f, 3f) }
    private const val PHONE = "M22 16.92v3a2 2 0 0 1-2.18 2 19.79 19.79 0 0 1-8.63-3.07 19.5 19.5 0 0 1-6-6 19.79 19.79 0 0 1-3.07-8.67A2 2 0 0 1 4.11 2h3a2 2 0 0 1 2 1.72 12.84 12.84 0 0 0 .7 2.81 2 2 0 0 1-.45 2.11L8.09 9.91a16 16 0 0 0 6 6l1.27-1.27a2 2 0 0 1 2.11-.45 12.84 12.84 0 0 0 2.81.7A2 2 0 0 1 22 16.92z"
    val Phone = icon("phone") { path(PHONE) }
    val PhoneIncoming = icon("phone-in") { path(PHONE); path("M16 2v6h6"); path("m22 2-6 6") }
    val PhoneOutgoing = icon("phone-out") { path(PHONE); path("m16 8 6-6"); path("M22 8V2h-6") }
    val PhoneMissed = icon("phone-missed") { path(PHONE); path("m16 2 6 6"); path("m22 2-6 6") }
    val Car = icon("car") {
        path("M19 17h2c.6 0 1-.4 1-1v-3c0-.9-.7-1.7-1.5-1.9C18.7 10.6 16 10 16 10s-1.3-1.4-2.2-2.3c-.5-.4-1.1-.7-1.8-.7H5c-.6 0-1.1.4-1.4.9l-1.4 2.9A3.7 3.7 0 0 0 2 12v4c0 .6.4 1 1 1h2")
        circle(7f, 17f, 2f); path("M9 17h6"); circle(17f, 17f, 2f)
    }
    /** Lucide car-front: the car's own (Mercedes) system, e.g. the Apps tile to the original screen. No logo. */
    val CarFront = icon("car-front") {
        path("m21 8-2 2-1.5-3.7A2 2 0 0 0 15.646 5H8.4a2 2 0 0 0-1.903 1.257L5 10 3 8")
        path("M7 14h.01"); path("M17 14h.01"); rect(3f, 10f, 18f, 8f, 2f); path("M5 18v2"); path("M19 18v2")
    }
    val Apps = icon("apps") { rect(3f, 3f, 7f, 7f, 1f); rect(14f, 3f, 7f, 7f, 1f); rect(14f, 14f, 7f, 7f, 1f); rect(3f, 14f, 7f, 7f, 1f) }
    val SkipBack = icon("skip-back") { path("M19 20 9 12l10-8z", fill = true); path("M5 19V5") }
    val SkipForward = icon("skip-forward") { path("m5 4 10 8-10 8z", fill = true); path("M19 5v14") }
    val Play = icon("play") { path("M7 4.5v15a1 1 0 0 0 1.5.86l12-7.5a1 1 0 0 0 0-1.72l-12-7.5A1 1 0 0 0 7 4.5z", fill = true) }
    val Pause = icon("pause") { rect(6f, 4f, 4f, 16f, 1f, fill = true); rect(14f, 4f, 4f, 16f, 1f, fill = true) }
    private const val HEART = "M19 14c1.49-1.46 3-3.21 3-5.5A5.5 5.5 0 0 0 16.5 3c-1.76 0-3 .5-4.5 2-1.5-1.5-2.74-2-4.5-2A5.5 5.5 0 0 0 2 8.5c0 2.3 1.5 4.05 3 5.5l7 7Z"
    val Heart = icon("heart") { path(HEART) }
    val HeartFilled = icon("heart-filled") { path(HEART, fill = true); path(HEART) }
    val Shuffle = icon("shuffle") {
        path("M2 18h1.4c1.3 0 2.5-.6 3.3-1.7l6.1-8.6c.7-1.1 2-1.7 3.3-1.7H22"); path("m18 2 4 4-4 4")
        path("M2 6h1.9c1.5 0 2.9.9 3.6 2.2"); path("M22 18h-5.9c-1.3 0-2.6-.7-3.3-1.8l-.5-.8"); path("m18 14 4 4-4 4")
    }
    val Repeat = icon("repeat") { path("m17 2 4 4-4 4"); path("M3 11v-1a4 4 0 0 1 4-4h14"); path("m7 22-4-4 4-4"); path("M21 13v1a4 4 0 0 1-4 4H3") }
    val Sun = icon("sun") {
        circle(12f, 12f, 4f)
        listOf("M12 2v2", "M12 20v2", "m4.93 4.93 1.41 1.41", "m17.66 17.66 1.41 1.41", "M2 12h2", "M20 12h2", "m6.34 17.66-1.41 1.41", "m19.07 4.93-1.41 1.41").forEach { path(it) }
    }
    val Moon = icon("moon") { path("M12 3a6 6 0 0 0 9 9 9 9 0 1 1-9-9Z") }
    val Cloud = icon("cloud") { path("M17.5 19H9a7 7 0 1 1 6.71-9h1.79a4.5 4.5 0 1 1 0 9Z") }
    val CloudSun = icon("cloud-sun") {
        path("M12 2v2"); path("m4.93 4.93 1.41 1.41"); path("M20 12h2"); path("m19.07 4.93-1.41 1.41")
        path("M15.947 12.65a4 4 0 0 0-5.925-4.128"); path("M13 22H7a5 5 0 1 1 4.9-6H13a3 3 0 0 1 0 6Z")
    }
    private const val CLOUD_BASE = "M4 14.899A7 7 0 1 1 15.71 8h1.79a4.5 4.5 0 0 1 2.5 8.242"
    val CloudRain = icon("cloud-rain") { path(CLOUD_BASE); path("M16 14v6"); path("M8 14v6"); path("M12 16v6") }
    val CloudDrizzle = icon("cloud-drizzle") { path(CLOUD_BASE); path("M8 19v1"); path("M8 14v1"); path("M16 19v1"); path("M16 14v1"); path("M12 21v1"); path("M12 16v1") }
    val CloudSnow = icon("cloud-snow") { path(CLOUD_BASE); listOf("M8 15h.01", "M8 19h.01", "M12 17h.01", "M12 21h.01", "M16 15h.01", "M16 19h.01").forEach { path(it) } }
    val CloudFog = icon("cloud-fog") { path(CLOUD_BASE); path("M16 17H7"); path("M17 21H9") }
    val CloudLightning = icon("cloud-lightning") { path("M6 16.326A7 7 0 1 1 15.71 8h1.79a4.5 4.5 0 0 1 .5 8.973"); path("m13 12-3 5h4l-3 5") }
    val Alert = icon("alert") { path("m21.73 18-8-14a2 2 0 0 0-3.48 0l-8 14A2 2 0 0 0 4 21h16a2 2 0 0 0 1.73-3Z"); path("M12 9v4"); path("M12 17h.01") }
    val Close = icon("x") { path("M18 6 6 18"); path("m6 6 12 12") }
    val Check = icon("check") { path("M20 6 9 17l-5-5") }
    val Fan = icon("fan") {
        path("M10.827 16.379a6.082 6.082 0 0 1-8.618-7.002l5.412 1.45a6.082 6.082 0 0 1 7.002-8.618l-1.45 5.412a6.082 6.082 0 0 1 8.618 7.002l-5.412-1.45a6.082 6.082 0 0 1-7.002 8.618l1.45-5.412Z")
        path("M12 12v.01")
    }
    val Volume = icon("volume") { path("M11 5 6 9H2v6h4l5 4V5z"); path("M15.54 8.46a5 5 0 0 1 0 7.07"); path("M19.07 4.93a10 10 0 0 1 0 14.14") }
    val VolumeMute = icon("volume-x") { path("M11 5 6 9H2v6h4l5 4V5z"); path("m22 9-6 6"); path("m16 9 6 6") }
    val Lock = icon("lock") { rect(3f, 11f, 18f, 11f, 2f); path("M7 11V7a5 5 0 0 1 10 0v4") }
    val Expand = icon("expand") { path("M15 3h6v6"); path("M9 21H3v-6"); path("M21 3l-7 7"); path("M3 21l7-7") }
    val Camera = icon("camera") { path("M14.5 4h-5L7 7H4a2 2 0 0 0-2 2v9a2 2 0 0 0 2 2h16a2 2 0 0 0 2-2V9a2 2 0 0 0-2-2h-3l-2.5-3z"); circle(12f, 13f, 3f) }
    val Monitor = icon("monitor") { rect(2f, 3f, 20f, 14f, 2f); path("M8 21h8"); path("M12 17v4") }
    val Navigation = icon("navigation") { path("M3 11 22 2l-9 19-2-8-8-2z") }
    val Spotify = icon("spotify") { circle(12f, 12f, 10f); path("M7 9.5c3.5-1 7.5-.6 10.5 1"); path("M7.5 13c3-.8 6-.4 8.5.9"); path("M8 16.3c2.3-.6 4.6-.3 6.5.7") }
    val Radio = icon("radio") {
        circle(12f, 12f, 2f); path("M16.24 7.76a6 6 0 0 1 0 8.49"); path("M7.76 16.24a6 6 0 0 1 0-8.49")
        path("M19.07 4.93a10 10 0 0 1 0 14.14"); path("M4.93 19.07a10 10 0 0 1 0-14.14")
    }
    val Bluetooth = icon("bluetooth") { path("m7 7 10 10-5 5V2l5 5L7 17") }
    val Youtube = icon("yt") { rect(2f, 5f, 20f, 14f, 4f); path("m10 9 5 3-5 3z", fill = true) }
    val Map = icon("map") {
        path("M14.106 5.553a2 2 0 0 0 1.788 0l3.659-1.83A1 1 0 0 1 21 4.619v12.764a1 1 0 0 1-.553.894l-4.553 2.277a2 2 0 0 1-1.788 0l-4.212-2.106a2 2 0 0 0-1.788 0l-3.659 1.83A1 1 0 0 1 3 19.381V6.618a1 1 0 0 1 .553-.894l4.553-2.277a2 2 0 0 1 1.788 0z")
        path("M15 5.764v15"); path("M9 3.236v15")
    }
    val Store = icon("store") { path("M6 2 3 6v14a2 2 0 0 0 2 2h14a2 2 0 0 0 2-2V6l-3-4Z"); path("M3 6h18"); path("M16 10a4 4 0 0 1-8 0") }
    val Smartphone = icon("smartphone") { rect(5f, 2f, 14f, 20f, 2f); path("M12 18h.01") }
    val Settings = icon("settings") { path("M20 7h-9"); path("M14 17H5"); circle(17f, 17f, 3f); circle(7f, 7f, 3f) }
    val Sliders = icon("sliders") {
        listOf("M4 21v-7", "M4 10V3", "M12 21v-9", "M12 8V3", "M20 21v-5", "M20 12V3", "M2 14h4", "M10 8h4", "M18 16h4").forEach { path(it) }
    }
    val Brightness = icon("brightness") { circle(12f, 12f, 4f); path("M12 3v1"); path("M12 20v1"); path("M3 12h1"); path("M20 12h1"); path("m5.6 5.6.7.7"); path("m17.7 17.7.7.7"); path("m5.6 18.4.7-.7"); path("m17.7 6.3.7-.7") }
    val Power = icon("power") { path("M12 2v10"); path("M18.4 6.6a9 9 0 1 1-12.77.04") }
    val Info = icon("info") { circle(12f, 12f, 10f); path("M12 16v-4"); path("M12 8h.01") }
    val User = icon("user") { path("M19 21v-2a4 4 0 0 0-4-4H9a4 4 0 0 0-4 4v2"); circle(12f, 7f, 4f) }
    val Parking = icon("parking") { rect(3f, 3f, 18f, 18f, 4f); path("M9 17V7h4a3 3 0 0 1 0 6H9") }
    val Bulb = icon("bulb") { path("M15 14c.2-1 .7-1.7 1.5-2.5 1-.9 1.5-2.2 1.5-3.5A6 6 0 0 0 6 8c0 1 .2 2.2 1.5 3.5.7.7 1.3 1.5 1.5 2.5"); path("M9 18h6"); path("M10 22h4") }
    val Gauge = icon("gauge") { path("m12 14 4-4"); path("M3.34 19a10 10 0 1 1 17.32 0") }
    val Shield = icon("shield") { path("M20 13c0 5-3.5 7.5-7.66 8.95a1 1 0 0 1-.67-.01C7.5 20.5 4 18 4 13V6a1 1 0 0 1 1-1c2 0 4.5-1.2 6.24-2.72a1.17 1.17 0 0 1 1.52 0C14.51 3.81 17 5 19 5a1 1 0 0 1 1 1z") }
    val Gear = icon("gear") { circle(12f, 12f, 3f); circle(12f, 12f, 8f) }
    val Back = icon("back") { path("m15 18-6-6 6-6") }
    val ChevronRight = icon("chevron-right") { path("m9 18 6-6-6-6") }

    /** The Media page's Library: books on a shelf, the last one leaning. */
    val Library = icon("library") { path("M5 4v16"); path("M10 4v16"); path("m15 5 4 15") }
    val TurnLeft = icon("turn-left") { path("M9 14 4 9l5-5"); path("M20 20v-7a4 4 0 0 0-4-4H4") }
    val TurnRight = icon("turn-right") { path("m15 14 5-5-5-5"); path("M4 20v-7a4 4 0 0 1 4-4h12") }
    val SlightLeft = icon("slight-left") { path("M7 17V7h10"); path("M17 17 7 7") }
    val SlightRight = icon("slight-right") { path("M7 7h10v10"); path("M7 17 17 7") }

    /** Motorway exit on the left: the road goes on ahead, the slip road leaves to the upper left. */
    val ExitLeft = icon("exit-left") { path("M17 21V3"); path("M17 14 7 4"); path("M7 10V4h6") }
    val Straight = icon("straight") { path("m5 12 7-7 7 7"); path("M12 19V5") }
    val Roundabout = icon("roundabout") { circle(12f, 9f, 4f); path("M12 22v-9"); path("m14.8 6.2 4.7-4.7"); path("M15 1.5h4.5V6") }
    val QrCode = icon("qr") {
        rect(3f, 3f, 7f, 7f, 1f); rect(14f, 3f, 7f, 7f, 1f); rect(3f, 14f, 7f, 7f, 1f)
        path("M14 14h3v3h-3z"); path("M21 14v.01"); path("M14 21h.01"); path("M21 21h-4v-4")
    }
    val UTurn = icon("u-turn") { path("M3 12a9 9 0 1 0 9-9 9.75 9.75 0 0 0-6.74 2.74L3 8"); path("M3 3v5h5") }
    val Flag = icon("flag") { path("M4 15s1-1 4-1 5 2 8 2 4-1 4-1V3s-1 1-4 1-5-2-8-2-4 1-4 1z"); path("M4 22v-7") }
}

/** An icon at [size] px-converted dp, tinted. */
@Composable
fun Icon(vector: ImageVector, size: Int, tint: Color, modifier: Modifier = Modifier) {
    Image(
        painter = rememberVectorPainter(vector),
        contentDescription = null,
        modifier = modifier.size(size.px),
        colorFilter = ColorFilter.tint(tint),
    )
}
