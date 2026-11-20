package app.clahome.car.decode

import app.clahome.core.Climate
import app.clahome.core.Radar

/**
 * Decodes the CAN-box frames the stock launcher logs as `canboxParse:[2e...]`.
 * A port of the non-Smartpie path of `com.backaudio.android.driver.can.CanboxParse.canProtocol`
 * (frame = 0x2E, type, length, payload..., checksum).
 *
 * Differences from the stock driver, all deliberate:
 * - Values the stock UI treats as invalid become null here (range >= 2047, RPM 0x3FFF, odd temperatures).
 * - Doors are never swapped for right-hand drive: the stock driver runs with `isLeftRudder = true` on this
 *   car and the ground truth (passenger = front LEFT door open) confirms the bits are physical sides.
 */
object CanFrameDecoder {

    fun hexToBytes(hex: String): ByteArray? {
        if (hex.length % 2 != 0 || hex.isEmpty()) return null
        val out = ByteArray(hex.length / 2)
        for (i in out.indices) {
            val hi = Character.digit(hex[2 * i], 16)
            val lo = Character.digit(hex[2 * i + 1], 16)
            if (hi < 0 || lo < 0) return null
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    /** `CanboxParse.checkCanbox`: length byte and the inverted additive checksum. */
    fun isValid(frame: ByteArray): Boolean {
        if (frame.size < 5 || frame[0] != 0x2E.toByte()) return false
        if (frame[2] != (frame.size - 4).toByte()) return false
        var sum = frame[1].toInt()
        for (i in 2 until frame.size - 1) sum += frame[i]
        return ((sum and 0xFF) xor 0xFF).toByte() == frame[frame.size - 1]
    }

    /** Decodes the hex payload of one `canboxParse:[...]` line. Null for invalid or uninteresting frames. */
    fun decode(hex: String): CanUpdate? {
        val frame = hexToBytes(hex) ?: return null
        if (!isValid(frame)) return null
        return try {
            decodeValid(frame)
        } catch (_: IndexOutOfBoundsException) {
            null // Short frame of a known type: ignore it like the stock driver's catch-all.
        }
    }

    private fun decodeValid(b: ByteArray): CanUpdate? = when (b[1].toInt() and 0xFF) {
        0x01 -> base(b)
        0x03 -> air(b)
        0x04, 0x05 -> radar(b)
        0x06 -> doors(b)
        0x07 -> CanUpdate.Running(speedKmh = u8(b, 3), rpm = validRpm(u16(b, 4)))
        0x12 -> CanUpdate.OriginalView(original = b[3].toInt() != 1, sourceCode = b[4].toInt())
        0x35 -> running35(b)
        0x36 -> CanUpdate.Running(speedKmh = u8(b, 5), rpm = validRpm(u16(b, 3)))
        0x37 -> panel(b)
        0x7F -> version(b)
        else -> null // 0x02 keys come from the decoded log lines; 0x08 clock is not used.
    }

    private fun base(b: ByteArray): CanUpdate.Base {
        val b1 = b[3].toInt()
        val speed = u8(b, 7)
        return CanUpdate.Base(
            powerOn = bit(b1, 4),
            inP = bit(b1, 3),
            reversing = bit(b1, 2),
            lowBeam = bit(b1, 1),
            accOn = bit(b1, 0),
            speedKmh = if (speed == 0xFF) null else speed,
        )
    }

    private fun doors(b: ByteArray): CanUpdate.Doors {
        val b1 = b[3].toInt()
        return CanUpdate.Doors(
            frontRight = bit(b1, 7),
            frontLeft = bit(b1, 6),
            rearRight = bit(b1, 5),
            rearLeft = bit(b1, 4),
            boot = bit(b1, 3),
            bonnet = bit(b1, 2),
            seatbeltWarning = bit(b1, 1) || bit(b1, 0),
        )
    }

    private fun running35(b: ByteArray): CanUpdate.Running35 {
        val lights = b[3].toInt()
        val brakes = b[4].toInt()
        val range = u16(b, 5)
        val rpmHi = u8(b, 7)
        val rpmLo = u8(b, 8)
        val tempRaw = u8(b, 9)
        val odometerTenths = (u8(b, 10).toLong() shl 24) or (u8(b, 11).toLong() shl 16) or
            (u8(b, 12).toLong() shl 8) or u8(b, 13).toLong()
        val temp = tempRaw / 2f - 40f
        return CanUpdate.Running35(
            fog = bit(lights, 0),
            lowBeam = bit(lights, 1),
            highBeam = bit(lights, 2),
            handbrake = bit(brakes, 0),
            footBrake = bit(brakes, 1),
            rangeKm = validRange(range),
            rpm = if (rpmHi == 0xFF && rpmLo == 0xFF) null else validRpm((rpmHi shl 8) or rpmLo),
            outsideTempC = validTemp(temp),
            odometerKm = if (odometerTenths > 0) odometerTenths / 10 else null,
        )
    }

    private fun air(b: ByteArray): CanUpdate.Air {
        val b1 = b[3].toInt()
        val b2 = b[4].toInt()
        val level = (b2 and 0x07) + if (b2 and 0x08 != 0) 0.5f else 0f
        return CanUpdate.Air(
            Climate(
                leftC = 15f + b[5] * 0.5f,
                rightC = 15f + b[6] * 0.5f,
                fan = level.toInt().coerceIn(0, 7),
                auto = bit(b1, 4) || bit(b1, 3),
                ac = bit(b1, 6),
                // Stock: iInnerLoop = bit5 == 0.
                recirc = !bit(b1, 5),
                defrost = bit(b1, 1),
            ),
        )
    }

    private fun radar(b: ByteArray): CanUpdate.RadarUpdate {
        val levels = IntArray(4) { radarLevel(b[3 + it]) }
        return CanUpdate.RadarUpdate(rear = b[1].toInt() == 0x04, levels = levels.toList())
    }

    private fun panel(b: ByteArray): CanUpdate.Panel {
        val b3 = b[3].toInt()
        return CanUpdate.Panel(sport = (b3 shr 2) and 3 != 0, espOff = (b[4].toInt() shr 6) and 3 != 0)
    }

    private fun version(b: ByteArray): CanUpdate.Version {
        val len = b[2].toInt() and 0xFF
        val text = String(b, 3, minOf(len, b.size - 4), Charsets.US_ASCII).trimEnd('\u0000').trim()
        return CanUpdate.Version(text.take(64))
    }

    private fun radarLevel(value: Byte): Int {
        val v = value.toInt() and 0xFF
        return if (v % 15 == 0) v / 15 else v / 15 + 1
    }

    // Stock RunningFrag: range is shown only for 0 < km < 2047.
    internal fun validRange(km: Int): Int? = km.takeIf { it in 1..2046 }

    // 0x3FFF is what the CAN box reports with the engine off.
    internal fun validRpm(rpm: Int): Int? = rpm.takeIf { it in 0 until 0x3FFF }

    // Stock RunningFrag: -40 < t < 87.5.
    internal fun validTemp(t: Float): Float? = t.takeIf { it > -40f && it < 87.5f }

    private fun bit(value: Int, n: Int) = (value shr n) and 1 == 1
    private fun u8(b: ByteArray, i: Int) = b[i].toInt() and 0xFF
    private fun u16(b: ByteArray, i: Int) = (u8(b, i) shl 8) or u8(b, i + 1)
}

/** What one CAN frame says. Null fields = not reported by this frame. */
sealed interface CanUpdate {
    /** Frame category, used to prefer raw frames over the stock launcher's decoded log lines. */
    val category: Category

    enum class Category { BASE, DOORS, RUNNING, AIR, RADAR, VIEW, OTHER }

    data class Base(
        val powerOn: Boolean,
        val inP: Boolean,
        val reversing: Boolean,
        val lowBeam: Boolean,
        val accOn: Boolean,
        val speedKmh: Int?,
    ) : CanUpdate {
        override val category get() = Category.BASE
    }

    data class Doors(
        val frontLeft: Boolean,
        val frontRight: Boolean,
        val rearLeft: Boolean,
        val rearRight: Boolean,
        val boot: Boolean,
        val bonnet: Boolean,
        val seatbeltWarning: Boolean,
    ) : CanUpdate {
        override val category get() = Category.DOORS
    }

    data class Running(val speedKmh: Int?, val rpm: Int?) : CanUpdate {
        override val category get() = Category.RUNNING
    }

    data class Running35(
        val fog: Boolean,
        val lowBeam: Boolean,
        val highBeam: Boolean,
        val handbrake: Boolean,
        val footBrake: Boolean,
        val rangeKm: Int?,
        val rpm: Int?,
        val outsideTempC: Float?,
        val odometerKm: Long?,
    ) : CanUpdate {
        override val category get() = Category.RUNNING
    }

    data class Air(val climate: Climate) : CanUpdate {
        override val category get() = Category.AIR
    }

    data class RadarUpdate(val rear: Boolean, val levels: List<Int>) : CanUpdate {
        override val category get() = Category.RADAR
    }

    data class OriginalView(val original: Boolean, val sourceCode: Int) : CanUpdate {
        override val category get() = Category.VIEW
    }

    data class Panel(val sport: Boolean, val espOff: Boolean) : CanUpdate {
        override val category get() = Category.OTHER
    }

    data class Version(val text: String) : CanUpdate {
        override val category get() = Category.OTHER
    }
}

/** Radar levels in the order [Radar] declares them. The stock driver's idle level is 12. */
internal fun Radar?.withLevels(rear: Boolean, l: List<Int>): Radar {
    val r = this ?: Radar(12, 12, 12, 12, 12, 12, 12, 12)
    return if (rear) {
        r.copy(rearLeft = l[0], rearLeftMid = l[1], rearRightMid = l[2], rearRight = l[3])
    } else {
        r.copy(frontLeft = l[0], frontLeftMid = l[1], frontRightMid = l[2], frontRight = l[3])
    }
}
