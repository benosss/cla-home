package app.clahome.car.decode

import app.clahome.core.ButtonState
import app.clahome.core.Climate
import app.clahome.core.InputKey
import app.clahome.core.Radar

/**
 * Decodes the CAN-box frames the stock launcher logs as `canboxParse:[2e...]`.
 * A port of the non-Smartpie path of `com.backaudio.android.driver.can.CanboxParse.canProtocol`
 * (frame = 0x2E, type, length, payload..., checksum). docs/car-data.md has the byte maps and which
 * frames each fixture contains.
 *
 * Differences from the stock driver, all deliberate:
 * - Values the stock UI treats as invalid become null here (range >= 2047, RPM 0x3FFF, odd temperatures).
 * - Doors are never swapped for right-hand drive: the stock driver runs with `isLeftRudder = true` on this
 *   car (its decoded `onCarBaseInfo` lines show bit 6 of 0x06 as `iLeftFrontOpen`) and the ground truth
 *   (passenger = front LEFT door open) confirms the bits are physical sides.
 * - The front radar frame's 4th sensor goes to front-right (the stock driver writes it to rear-right).
 * - 0x37 (stock: `SCarPanelInfo`, sport/ESP) is not in any capture from this car, so its meaning is
 *   unverified: it is reported as [CanUpdate.Unknown] and logged, and ESP/Sport stay "not reported".
 */
object CanFrameDecoder {

    /** Highest speed we accept from a frame (a CLA 180 tops out near 215 km/h); above is an invalid marker. */
    const val MAX_PLAUSIBLE_SPEED_KMH = 250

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

    /** Decodes the hex payload of one `canboxParse:[...]` line. Null for invalid frames. */
    fun decode(hex: String): CanUpdate? {
        val frame = hexToBytes(hex) ?: return null
        if (!isValid(frame)) return null
        return try {
            decodeValid(frame, hex)
        } catch (_: IndexOutOfBoundsException) {
            null // Short frame of a known type: ignore it like the stock driver's catch-all.
        }
    }

    private fun decodeValid(b: ByteArray, hex: String): CanUpdate = when (val type = b[1].toInt() and 0xFF) {
        0x01 -> base(b)
        0x02 -> key(b)
        0x03 -> air(b)
        0x04, 0x05 -> radar(b)
        0x06 -> doors(b)
        0x07 -> CanUpdate.Running(speedKmh = validSpeed(u8(b, 3)), rpm = validRpm(u16(b, 4)))
        0x08 -> clock(b)
        0x12 -> CanUpdate.OriginalView(original = b[3].toInt() != 1, sourceCode = b[4].toInt())
        0x35 -> running35(b)
        // Stock analyzeCarRunningInfoPro2. Identified on this car: every 0x36 in the capture reads RPM 0x3FFF
        // and speed 0, matching 0x35's RPM marker and the 0 km/h on the cluster at the time.
        0x36 -> CanUpdate.Running(speedKmh = validSpeed(u8(b, 5)), rpm = validRpm(u16(b, 3)))
        0x7F -> version(b)
        else -> CanUpdate.Unknown(type, hex) // 0x37 (unverified), 0x0A (sent once after ACC on) and the rest.
    }

    private fun base(b: ByteArray): CanUpdate.Base {
        val b1 = b[3].toInt()
        return CanUpdate.Base(
            powerOn = bit(b1, 4),
            inP = bit(b1, 3),
            reversing = bit(b1, 2),
            lowBeam = bit(b1, 1),
            accOn = bit(b1, 0),
            // Stock: 0xFF = no speed in this frame.
            speedKmh = u8(b, 7).takeIf { it != 0xFF }?.let(::validSpeed),
        )
    }

    /**
     * Stock analyzeIdriverPro: byte 3 = `EIdriverEnum` code, byte 4 = 0 up / 1 down / 2 long press.
     * Decoded for diagnostics and the fixture cross-check only: input comes from the stock launcher's
     * `onHandleIdriver` lines, which are exactly the keys it acted on (and injected as DPAD keys).
     */
    private fun key(b: ByteArray): CanUpdate.Key {
        if (b.size < 6) throw IndexOutOfBoundsException()
        val code = u8(b, 3)
        val state = when (b[4].toInt()) {
            0 -> ButtonState.UP
            2 -> ButtonState.LONG_PRESS
            else -> ButtonState.DOWN
        }
        return CanUpdate.Key(code, IDRIVER_KEYS[code] ?: InputKey.OTHER, state)
    }

    /** Stock analyzeTimePro: the car's clock (year-2000, month, day, 12/24 h flag + hour, minute). */
    private fun clock(b: ByteArray): CanUpdate.CarClock {
        val hourByte = u8(b, 6)
        return CanUpdate.CarClock(
            year = 2000 + u8(b, 3),
            month = u8(b, 4),
            day = u8(b, 5),
            hour = hourByte and 0x7F,
            minute = u8(b, 7),
            twelveHour = bit(hourByte, 7),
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
            // Stock: iSafetyBelt = bit1 || bit0; true = not fastened (its UI shows "seatbelt off").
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
            // The stock RunningFrag shows totalMileage / 10 km.
            odometerKm = if (odometerTenths > 0) odometerTenths / 10 else null,
        )
    }

    private fun air(b: ByteArray): CanUpdate.Air {
        val b1 = b[3].toInt()
        val b2 = b[4].toInt()
        val level = (b2 and 0x07) + if (b2 and 0x08 != 0) 0.5f else 0f
        return CanUpdate.Air(
            Climate(
                // isLeftRudder: byte 5 = left, byte 6 = right (physical sides, like the doors).
                leftC = 15f + b[5] * 0.5f,
                rightC = 15f + b[6] * 0.5f,
                fan = level.toInt().coerceIn(0, 7),
                auto = bit(b1, 4) || bit(b1, 3),
                ac = bit(b1, 6),
                // Stock: iInnerLoop = bit5 == 0.
                recirc = !bit(b1, 5),
                defrost = bit(b1, 1),
                on = bit(b1, 7),
            ),
        )
    }

    private fun radar(b: ByteArray): CanUpdate.RadarUpdate {
        val levels = IntArray(4) { radarLevel(b[3 + it]) }
        return CanUpdate.RadarUpdate(rear = b[1].toInt() == 0x04, levels = levels.toList())
    }

    private fun version(b: ByteArray): CanUpdate.Version {
        val len = b[2].toInt() and 0xFF
        val text = String(b, 3, minOf(len, b.size - 4), Charsets.US_ASCII)
            .filter { it in ' '..'~' }
            .trim()
        return CanUpdate.Version(text.take(64))
    }

    /** Stock getRadarLevel: ceil(raw / 15). The idle value on this car is raw 0xA6 = level 12. */
    private fun radarLevel(value: Byte): Int {
        val v = value.toInt() and 0xFF
        return if (v % 15 == 0) v / 15 else v / 15 + 1
    }

    // Stock RunningFrag: range is shown only for 0 < km < 2047.
    internal fun validRange(km: Int): Int? = km.takeIf { it in 1..2046 }

    // 0x3FFF is what the CAN box reports with the engine off (every frame in the captures).
    internal fun validRpm(rpm: Int): Int? = rpm.takeIf { it in 0 until 0x3FFF }

    // Stock RunningFrag: -40 < t < 87.5.
    internal fun validTemp(t: Float): Float? = t.takeIf { it > -40f && it < 87.5f }

    internal fun validSpeed(kmh: Int): Int? = kmh.takeIf { it in 0..MAX_PLAUSIBLE_SPEED_KMH }

    /** `PublicEnum.EIdriverEnum` codes for the keys this car's wheel and console knob send. */
    private val IDRIVER_KEYS: Map<Int, InputKey> = mapOf(
        1 to InputKey.VOL_ADD,
        2 to InputKey.VOL_DES,
        6 to InputKey.MUTE,
        8 to InputKey.PICK_UP,
        9 to InputKey.HANG_UP,
        10 to InputKey.UP,
        11 to InputKey.DOWN,
        12 to InputKey.HOME,
        13 to InputKey.PRESS,
        14 to InputKey.RIGHT,
        15 to InputKey.LEFT,
        16 to InputKey.BACK,
        25 to InputKey.SPEECH,
        64 to InputKey.TURN_RIGHT,
        65 to InputKey.TURN_LEFT,
    )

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

    /** A wheel or knob key as the CAN box sent it (diagnostics only; see [CanFrameDecoder]). */
    data class Key(val code: Int, val key: InputKey, val state: ButtonState) : CanUpdate {
        override val category get() = Category.OTHER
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

    /** `iOriginal` = the car's original Audio 20 screen is shown; [sourceCode] = `EControlSource` code. */
    data class OriginalView(val original: Boolean, val sourceCode: Int) : CanUpdate {
        override val category get() = Category.VIEW
    }

    /** The car's clock. The stock launcher already sets the system time from it; we only decode it. */
    data class CarClock(
        val year: Int,
        val month: Int,
        val day: Int,
        val hour: Int,
        val minute: Int,
        val twelveHour: Boolean,
    ) : CanUpdate {
        override val category get() = Category.OTHER
    }

    /**
     * 0x7F, which the stock driver calls the CAN-box info string, e.g. `LY-Benz-V242,B7,83,F0,A4`. Only the
     * first field is a version: on this car the last field counts up every minute and the second follows
     * ACC (B7 on, 37 in standby).
     */
    data class Version(val text: String) : CanUpdate {
        override val category get() = Category.OTHER

        /** The stable part: the CAN-box model and firmware (`LY-Benz-V242`). */
        val model: String get() = text.substringBefore(',').trim()
    }

    /** A valid frame whose meaning on this car is not known (0x37, 0x0A, ...). Logged, never used. */
    data class Unknown(val type: Int, val hex: String) : CanUpdate {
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
