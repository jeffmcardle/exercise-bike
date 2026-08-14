package com.shamsway.omni

import java.util.UUID

/**
 * Nautilus / Bowflex "Omni" console BLE protocol.
 *
 * Ported from nautilus_omni.py in the parent repo, which was reverse-engineered
 * from Nautilus Trainer 2 v1.2.0-47 and verified against a real R618. See
 * CLAUDE.md for the full derivation and citations. Anything surprising in here
 * is surprising because the hardware is, not because the port is loose.
 */
object Omni {

    // ---- Services ---------------------------------------------------------
    /** The R618 advertises this. Per-model; the record characteristics are shared. */
    val SERVICE_MY17_618_BIKE: UUID =
        UUID.fromString("44f8d44f-7e03-4baf-9cc1-bd5a9c7a076b")

    val MACHINE_SERVICES: Map<UUID, String> = listOf(
        "ac8f2400-9804-11e3-b25b-0002a5d5c51b" to "MY14 Bike / Elliptical",
        "4b2387a0-be8e-11e3-8039-0002a5d5c51b" to "MY14 Treadmill",
        "219fbae0-9df6-11e5-a87d-0002a5d5c51b" to "MY16 Bike / Elliptical",
        "4f61e700-9df6-11e5-b820-0002a5d5c51b" to "MY16 Treadmill",
        "19df5b20-31c7-11e6-a336-0002a5d5c51b" to "MY16 Treadmill (Intl)",
        "7df7a3f7-f013-492f-a58e-68a8f078ab96" to "E628 Elliptical (Intl)",
        "b1f93401-d4bd-4839-b7d7-b7434e9656cc" to "UR628 Upright Bike (Intl)",
        "386c91ac-d22c-4b23-9325-e39a3c456003" to "MY16 Recumbent Bike (Intl)",
        "f12f71ab-c228-45f2-98a2-6654f9adbe78" to "MY17 T618 Treadmill",
        "3d455463-07ab-4bce-a678-a33c433a5973" to "MY17 E618 Elliptical",
        "44f8d44f-7e03-4baf-9cc1-bd5a9c7a076b" to "MY17 618 Bike",
        "89e14b5e-a841-48ad-b580-935f4545fffc" to "MY17 T616 Treadmill",
        "3a1a1d3f-3d83-4c43-aa7b-81664ed75ec8" to "MY17 E616 Elliptical",
        "f755c9cf-e1fc-4ecd-8d90-f2d7ebf56b81" to "MY17 UR616 Upright Bike"
    ).associate { UUID.fromString(it.first) to it.second }

    // ---- Characteristics --------------------------------------------------
    val CHAR_COMMAND: UUID = UUID.fromString("1717b3c0-9803-11e3-90e1-0002a5d5c51b")
    val CHAR_ACK: UUID = UUID.fromString("35ddd0a0-9803-11e3-9a8b-0002a5d5c51b")
    val CHAR_DATA: UUID = UUID.fromString("4ed124e0-9803-11e3-b14c-0002a5d5c51b")
    val CHAR_EVENT: UUID = UUID.fromString("5c7d82a0-9803-11e3-8a6c-0002a5d5c51b")
    val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    // ---- Commands ---------------------------------------------------------
    const val CMD_GET_STATUS = 13
    const val CMD_GET_PRODUCT_DATA = 21
    const val CMD_GET_SYSTEM_DATA = 23
    const val CMD_GET_USER_DATA = 24
    const val CMD_GET_WORKOUT_DATA = 25

    // ---- TLV tags ---------------------------------------------------------
    const val T_PROGRAM_ID = 25
    const val T_USER_INDEX = 40
    const val T_USER_NUM_WORKOUTS = 41
    const val T_USER_AGE = 42
    const val T_USER_GENDER = 43
    const val T_USER_UNITS = 44
    const val T_USER_WEIGHT = 45
    const val T_USER_HEIGHT = 46
    const val T_USER_NAME = 47
    const val T_WORKOUT_INDEX = 50
    const val T_WORKOUT_RECORD_ID = 51
    const val T_WORKOUT_DATE = 52
    const val T_WORKOUT_FINISH_TIME = 54
    const val T_WORKOUT_DELTA_TIME = 55
    const val T_WORKOUT_ELAPSED_TIME = 60
    const val T_WORKOUT_CALORIES = 61
    const val T_WORKOUT_DISTANCE = 62
    const val T_WORKOUT_FITNESS_SCORE = 63
    const val T_WORKOUT_FITNESS_QUAL = 64
    const val T_WORKOUT_AVG_HR = 70
    const val T_WORKOUT_AVG_HR_TIME = 71
    const val T_WORKOUT_AVG_RESISTANCE = 72
    const val T_WORKOUT_AVG_RPM = 75
    const val T_WORKOUT_AVG_POWER = 76
    const val T_WORKOUT_AVG_SPEED = 77
    const val T_WORKOUT_AVG_INCLINE = 78
    const val T_WORKOUT_AVG_LAP_TIME = 79
    const val T_WORKOUT_LAPS_COMPLETED = 80
    const val T_CLOCK_RESET_COUNT = 122
    const val T_FLAGS = 207

    /** The record-index field is one byte, so this is a hard protocol ceiling. */
    const val MAX_RECORD_INDEX = 255

    const val EVENT_LIVE = 0x20
    const val EVENT_CONSOLE_STATE = 0x09

    /** Solved against workout record #418; see CLAUDE.md. Neither uses a clock. */
    const val MILES_PER_COUNT = 2.964653e-06
    const val JOULES_PER_COUNT = 2.194351e-04

    const val KM_PER_MILE = 1.6093440055847168

    private val STATUS_TEXT = mapOf(
        1 to "console is busy",
        2 to "no workout record",
        4 to "user index invalid",
        8 to "checksum was not correct",
        9 to "parameter invalid",
        10 to "command unknown"
    )

    class OmniException(message: String) : Exception(message)

    // ---- Packet building --------------------------------------------------
    //
    // [0] length  [1] sequence  [2] checksum  [3] status  [4] command  [5..] TLV
    // The checksum makes the whole packet sum to 0 mod 256.

    private fun build(seq: Int, cmd: Int, payload: ByteArray = ByteArray(0)): ByteArray {
        val pkt = ByteArray(5 + payload.size)
        pkt[0] = (5 + payload.size).toByte()
        pkt[1] = seq.toByte()
        pkt[2] = 0
        pkt[3] = 0
        pkt[4] = cmd.toByte()
        payload.copyInto(pkt, 5)
        var sum = 0
        for (b in pkt) sum += (b.toInt() and 0xFF)
        pkt[2] = ((-sum) and 0xFF).toByte()
        return pkt
    }

    fun cmdGetStatus(): ByteArray = build(3, CMD_GET_STATUS)
    fun cmdGetProductData(): ByteArray = build(4, CMD_GET_PRODUCT_DATA)
    fun cmdGetSystemData(): ByteArray = build(5, CMD_GET_SYSTEM_DATA)

    fun cmdGetUserData(userIndex: Int): ByteArray =
        build(6, CMD_GET_USER_DATA, byteArrayOf(T_USER_INDEX.toByte(), userIndex.toByte()))

    fun cmdGetWorkoutData(userIndex: Int, recordIndex: Int): ByteArray {
        if (recordIndex !in 0..MAX_RECORD_INDEX) {
            throw OmniException(
                "record index $recordIndex out of range; the protocol index " +
                    "field is one byte so only 0..$MAX_RECORD_INDEX are addressable"
            )
        }
        return build(
            20, CMD_GET_WORKOUT_DATA,
            byteArrayOf(
                T_USER_INDEX.toByte(), userIndex.toByte(),
                T_WORKOUT_INDEX.toByte(), recordIndex.toByte(),
                0
            )
        )
    }

    // ---- Response parsing -------------------------------------------------

    /** Little-endian cursor over a response record's TLV payload. */
    private class Reader(val buf: ByteArray) {
        var pos = 5
        val end = if (buf.isNotEmpty()) (buf[0].toInt() and 0xFF) else 0
        fun more() = pos < end && pos < buf.size
        fun tag(): Int = (buf[pos++].toInt() and 0xFF)
        fun u8(): Int = (buf[pos++].toInt() and 0xFF)
        fun u16(): Int {
            val v = (buf[pos].toInt() and 0xFF) or ((buf[pos + 1].toInt() and 0xFF) shl 8)
            pos += 2
            return v
        }
        fun skip(n: Int) { pos += n }
        fun string(): String {
            val n = buf[pos++].toInt() and 0xFF
            val s = String(buf, pos, minOf(n, buf.size - pos), Charsets.US_ASCII)
            pos += n
            return s
        }
    }

    fun checkResponse(buf: ByteArray, expectCmd: Int? = null) {
        if (buf.size < 5) throw OmniException("short response (${buf.size} bytes)")
        val status = buf[3].toInt() and 0xFF
        if (status != 0) throw OmniException(STATUS_TEXT[status] ?: "unknown error $status")
        val cmd = buf[4].toInt() and 0xFF
        if (expectCmd != null && cmd != expectCmd) {
            throw OmniException("expected reply to cmd $expectCmd, got $cmd")
        }
    }

    data class Workout(
        val recordId: Int = 0,
        val userIndex: Int = 0,
        val programId: Int = 0,
        val year: Int = 0, val month: Int = 0, val day: Int = 0,
        val hour: Int = 0, val minute: Int = 0, val second: Int = 0,
        val elapsedSec: Int = 0,
        val calories: Int = 0,
        val distanceRaw: Int = 0,
        val avgSpeedRaw: Int = 0,
        val avgRpm: Int = 0,
        val avgResistance: Int = 0,
        val avgPowerRaw: Int = 0,
        val avgHr: Int = 0,
        val avgHrTime: Int = 0,
        val fitnessScore: Int = 0
    ) {
        // The protocol's house convention is hundredths, imperial on the wire.
        val distanceMiles: Double get() = distanceRaw / 100.0
        val distanceKm: Double get() = distanceMiles * KM_PER_MILE
        val avgSpeedMph: Double get() = avgSpeedRaw / 100.0
        val avgSpeedKph: Double get() = avgSpeedMph * KM_PER_MILE
        /** The original app forgot to scale this and showed "4325 W". */
        val avgPowerWatts: Double get() = avgPowerRaw / 100.0
    }

    fun parseWorkout(buf: ByteArray): Workout {
        checkResponse(buf, CMD_GET_WORKOUT_DATA)
        var w = Workout()
        val r = Reader(buf)
        while (r.more()) {
            when (r.tag()) {
                T_PROGRAM_ID -> w = w.copy(programId = r.u8())
                T_USER_INDEX -> w = w.copy(userIndex = r.u8())
                T_WORKOUT_RECORD_ID -> w = w.copy(recordId = r.u16())
                T_WORKOUT_DATE -> {
                    val d = r.u8(); val m = r.u8(); val y = r.u16()
                    w = w.copy(day = d, month = m, year = y)
                }
                T_WORKOUT_FINISH_TIME -> {
                    // The app skips the first value byte, then reads sec/min/hour.
                    r.skip(1)
                    val s = r.u8(); val mi = r.u8(); val h = r.u8()
                    w = w.copy(second = s, minute = mi, hour = h)
                }
                T_WORKOUT_DELTA_TIME -> r.skip(4)
                T_WORKOUT_ELAPSED_TIME -> w = w.copy(elapsedSec = r.u16())
                T_WORKOUT_CALORIES -> w = w.copy(calories = r.u16())
                T_WORKOUT_DISTANCE -> w = w.copy(distanceRaw = r.u16())
                T_WORKOUT_FITNESS_SCORE -> w = w.copy(fitnessScore = r.u8())
                T_WORKOUT_FITNESS_QUAL -> r.skip(1)
                T_WORKOUT_AVG_HR -> w = w.copy(avgHr = r.u8())
                T_WORKOUT_AVG_HR_TIME -> w = w.copy(avgHrTime = r.u16())
                T_WORKOUT_AVG_RESISTANCE -> w = w.copy(avgResistance = r.u8())
                T_WORKOUT_AVG_RPM -> w = w.copy(avgRpm = r.u8())
                T_WORKOUT_AVG_POWER -> w = w.copy(avgPowerRaw = r.u16())
                T_WORKOUT_AVG_SPEED -> w = w.copy(avgSpeedRaw = r.u16())
                T_WORKOUT_AVG_INCLINE -> r.skip(1)
                T_WORKOUT_AVG_LAP_TIME -> r.skip(2)
                T_WORKOUT_LAPS_COMPLETED -> r.skip(2)
                T_CLOCK_RESET_COUNT -> r.skip(2)
                T_FLAGS -> r.skip(1)
                else -> r.skip(1)
            }
        }
        return w
    }

    data class UserData(
        val userIndex: Int = 0,
        val numWorkouts: Int = 0,
        val age: Int = 0,
        val gender: Int = 0,
        /** 1 = console displays metric. The wire stays imperial regardless. */
        val units: Int = 0,
        val weightRaw: Int = 0,
        val heightRaw: Int = 0,
        val name: String = ""
    ) {
        val weightLb: Double get() = weightRaw / 100.0
        val heightIn: Double get() = heightRaw / 100.0
        /** Only this many are reachable, whatever numWorkouts claims. */
        val readableWorkouts: Int get() = minOf(numWorkouts, MAX_RECORD_INDEX + 1)
    }

    fun parseUser(buf: ByteArray): UserData {
        checkResponse(buf, CMD_GET_USER_DATA)
        var u = UserData()
        val r = Reader(buf)
        while (r.more()) {
            when (r.tag()) {
                T_USER_INDEX -> u = u.copy(userIndex = r.u8())
                T_USER_NUM_WORKOUTS -> u = u.copy(numWorkouts = r.u16())
                T_USER_AGE -> u = u.copy(age = r.u8())
                T_USER_GENDER -> u = u.copy(gender = r.u8())
                T_USER_UNITS -> u = u.copy(units = r.u8())
                T_USER_WEIGHT -> u = u.copy(weightRaw = r.u16())
                T_USER_HEIGHT -> u = u.copy(heightRaw = r.u16())
                T_USER_NAME -> u = u.copy(name = r.string().trim())
                else -> r.skip(1)
            }
        }
        return u
    }

    // ---- Live event frames ------------------------------------------------

    sealed class Event {
        data class ConsoleState(val user: Int, val state: Int) : Event()
        data class Live(
            val seq: Long,
            val distAcc: Int,
            val workAcc: Long,
            val resistance: Int
        ) : Event()
        data class Unknown(val code: Int, val raw: ByteArray) : Event()
    }

    /**
     * Decode a CHAR_EVENT frame.
     *
     * Layout (17 bytes for code 0x20):
     *   [0] length  [1] code  [2] 0
     *   [3:7]  u32 frame sequence, +32 every frame -- NOT a clock
     *   [7] 0
     *   [8:10]  u16 distance accumulator (wraps at 65536)
     *   [10:14] u32 work accumulator
     *   [14:16] 0
     *   [16] resistance level
     */
    fun parseEvent(buf: ByteArray): Event? {
        if (buf.size < 2) return null
        val code = buf[1].toInt() and 0xFF
        if (code == EVENT_CONSOLE_STATE && buf.size >= 4) {
            return Event.ConsoleState(buf[2].toInt() and 0xFF, buf[3].toInt() and 0xFF)
        }
        if (code == EVENT_LIVE && buf.size >= 17) {
            fun u8(i: Int) = buf[i].toInt() and 0xFF
            val seq = (u8(3).toLong()) or (u8(4).toLong() shl 8) or
                (u8(5).toLong() shl 16) or (u8(6).toLong() shl 24)
            val dist = u8(8) or (u8(9) shl 8)
            val work = (u8(10).toLong()) or (u8(11).toLong() shl 8) or
                (u8(12).toLong() shl 16) or (u8(13).toLong() shl 24)
            return Event.Live(seq, dist, work, u8(16))
        }
        return Event.Unknown(code, buf)
    }
}

/**
 * Turns successive live frames into rates.
 *
 * Timing comes from arrival time. The frame's `[3:7]` field advances by exactly
 * 32 per frame and is a *revolution* counter, not a clock -- its rate is the
 * rider's cadence, which is the only place cadence exists live.
 *
 * **[speedMph] and [distanceMiles] are known to be wrong** and are kept only so
 * the screen has something to draw until the calibration ride lands. They derive
 * from accumulator A, which hardware testing showed to be a ~1023 Hz wall clock
 * rather than a distance counter, so they are pinned near 10.9 mph no matter how
 * the bike is ridden. [cadenceRpm] and [powerWatts] are the two live numbers that
 * actually measure the rider. See "Calibration constants" in CLAUDE.md.
 */
class LiveDecoder(private val smoothFrames: Int = 3) {

    data class Sample(
        val speedMph: Double,
        val distanceMiles: Double,
        val powerWatts: Double,
        val energyJoules: Double,
        val cadenceRpm: Double,
        /** Revolutions since reset over elapsed time -- no smoothing window,
         *  so it settles rather than chasing the last few frames. */
        val avgCadenceRpm: Double,
        val resistance: Int,
        val elapsedSec: Double,
        val droppedFrames: Int
    )

    /** One frame's contribution to the smoothing window. */
    private data class Tick(
        val secs: Double,
        val dist: Int,
        val work: Long,
        /** Revolutions this frame covers -- >1 when frames were dropped. */
        val revs: Double,
    )

    private var prev: Omni.Event.Live? = null
    private var prevT = 0L
    private var elapsed = 0.0
    private var totalDist = 0L
    private var totalWork = 0L
    private var totalRevs = 0.0
    private var dropped = 0
    private val recent = ArrayDeque<Tick>()

    fun reset() {
        prev = null; elapsed = 0.0; totalDist = 0; totalWork = 0; dropped = 0
        totalRevs = 0.0
        recent.clear()
    }

    fun update(ev: Omni.Event.Live, nowNanos: Long = System.nanoTime()): Sample? {
        val p = prev
        if (p == null) {
            prev = ev; prevT = nowNanos
            return null
        }
        val dSeq = ev.seq - p.seq
        if (dSeq <= 0) return null
        if (dSeq > 32) dropped += (dSeq / 32 - 1).toInt()

        val secs = (nowNanos - prevT) / 1e9
        if (secs <= 0) return null

        val dDist = ((ev.distAcc - p.distAcc) and 0xFFFF)
        val dWork = ev.workAcc - p.workAcc
        elapsed += secs
        totalDist += dDist
        totalWork += dWork
        totalRevs += dSeq / 32.0

        // dSeq / 32 rather than a flat 1.0: a dropped frame still happened on the
        // bike, and the console counted its revolutions. Charging them to the
        // longer interval keeps cadence honest across a stuttering link.
        recent.addLast(Tick(secs, dDist, dWork, dSeq / 32.0))
        while (recent.size > smoothFrames) recent.removeFirst()
        val st = recent.sumOf { it.secs }
        val sd = recent.sumOf { it.dist.toLong() }
        val sw = recent.sumOf { it.work }
        val sr = recent.sumOf { it.revs }

        prev = ev; prevT = nowNanos
        return Sample(
            speedMph = (sd / st) * Omni.MILES_PER_COUNT * 3600,
            distanceMiles = totalDist * Omni.MILES_PER_COUNT,
            powerWatts = (sw / st) * Omni.JOULES_PER_COUNT,
            energyJoules = totalWork * Omni.JOULES_PER_COUNT,
            cadenceRpm = (sr / st) * 60,
            avgCadenceRpm = if (elapsed > 0) totalRevs / elapsed * 60 else 0.0,
            resistance = ev.resistance,
            elapsedSec = elapsed,
            droppedFrames = dropped
        )
    }
}
