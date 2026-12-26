package com.nb6rules.obraessentials.farlink

import java.util.Locale
import kotlin.math.roundToInt

// Port of ParamCatalog.swift.

enum class WriteState { WAITING, VERIFIED, MISMATCH, TIMED_OUT }
data class PendingWrite(val value: Int, val sentAt: Long, val state: WriteState, val got: Int = 0)

sealed class Enc {
    data class Word(val scale: Double, val signed: Boolean = false) : Enc()
    data class Low(val scale: Double) : Enc()
    data class High(val scale: Double) : Enc()
    data class Bits(val shift: Int, val width: Int) : Enc()
}

enum class Risk { LOW, MEDIUM, HIGH }

class ParamDef(
    val group: String, val name: String, val address: Int, val enc: Enc, val min: Double, val max: Double,
    val help: String, val unit: String = "", val step: Double = 1.0, val options: List<String>? = null, val risk: Risk = Risk.LOW,
) {
    fun display(word: Int): Double = when (enc) {
        is Enc.Word -> (if (enc.signed) word.toShort().toInt() else word) * enc.scale
        is Enc.Low -> (word and 0xFF) * enc.scale
        is Enc.High -> (word shr 8) * enc.scale
        is Enc.Bits -> ((word shr enc.shift) and ((1 shl enc.width) - 1)).toDouble()
    }

    /** Read-modify-write: bits outside this setting are preserved. */
    fun encode(value: Double, current: Int): Int {
        val v = value.coerceIn(min, max)
        return when (enc) {
            is Enc.Word -> (v / enc.scale).roundToInt().let { if (enc.signed) it.coerceIn(-32768, 32767) and 0xFFFF else it.coerceIn(0, 65535) }
            is Enc.Low -> (current and 0xFF00) or (v / enc.scale).roundToInt().coerceIn(0, 255)
            is Enc.High -> (current and 0x00FF) or ((v / enc.scale).roundToInt().coerceIn(0, 255) shl 8)
            is Enc.Bits -> {
                val mask = ((1 shl enc.width) - 1) shl enc.shift
                (current and mask.inv() and 0xFFFF) or ((v.toInt() shl enc.shift) and mask)
            }
        }
    }

    fun number(v: Double): String = String.format(Locale.US, "%.${if (step < 1) (if (step < 0.1) 2 else 1) else 0}f", v)

    fun format(v: Double): String {
        options?.getOrNull(v.toInt())?.let { return it }
        return if (unit.isEmpty()) number(v) else "${number(v)} $unit"
    }
}

object ParamCatalog {
    val all = listOf(
        ParamDef("Motor", "Motor direction", 0x0B, Enc.Bits(15, 1), 0.0, 1.0, "Flips which way the motor spins for forward. Takes effect after a controller reset.", options = listOf("Normal", "Reversed"), risk = Risk.MEDIUM),
        ParamDef("Motor", "Pole pairs", 0x14, Enc.Low(1.0), 1.0, 60.0, "Motor pole pairs. Normally set by self-learning; a wrong value breaks speed readings and control.", risk = Risk.HIGH),
        ParamDef("Motor", "Rated speed", 0x18, Enc.Word(1.0), 100.0, 20000.0, "Motor speed at rated voltage. Detected during self-learning.", "rpm", 10.0, risk = Risk.MEDIUM),
        ParamDef("Motor", "Max speed", 0x15, Enc.Word(1.0), 100.0, 20000.0, "Speed cap. Going above rated speed uses field weakening — keep (max − rated)/rated under ~50% for hub motors.", "rpm", 10.0, risk = Risk.MEDIUM),
        ParamDef("Motor", "Reverse speed", 0x28, Enc.Word(1.0), 0.0, 10000.0, "Maximum speed in reverse.", "rpm", 10.0),
        ParamDef("Motor", "Rated power", 0x16, Enc.Word(1.0), 100.0, 30000.0, "Nameplate motor power. Mostly affects power display.", "W", 50.0),

        ParamDef("Current", "Max line (battery) current", 0x19, Enc.Word(0.25), 1.0, 1000.0, "Battery bus current limit — sets peak power. Do not exceed your battery's or BMS discharge rating.", "A", risk = Risk.HIGH),
        ParamDef("Current", "Max phase current", 0x2D, Enc.Word(0.25), 1.0, 2000.0, "Motor phase current limit — sets peak torque. Never exceed the controller's factory value; that is how controllers burn.", "A", risk = Risk.HIGH),
        ParamDef("Current", "Regen stop current", 0x30, Enc.Word(1.0), 0.0, 2000.0, "Regenerative braking current when braking (raw units as stored).", risk = Risk.MEDIUM),
        ParamDef("Current", "Max regen current", 0x31, Enc.Word(1.0), 0.0, 2000.0, "Maximum regenerative current (raw units as stored).", risk = Risk.MEDIUM),

        ParamDef("Throttle", "Throttle response", 0x1A, Enc.Bits(2, 2), 0.0, 2.0, "Throttle curve shape.", options = listOf("Linear", "Sport", "ECO")),
        ParamDef("Throttle", "Acceleration sensitivity", 0x2F, Enc.Word(1.0), 8.0, 224.0, "Higher = faster throttle response. ~32 for road use, 64–128 sporty, 224 track."),
        ParamDef("Throttle", "Deceleration sensitivity", 0x2B, Enc.Word(1.0), 16.0, 224.0, "Higher = less lag when you roll off the throttle."),
        ParamDef("Throttle", "Throttle low threshold", 0x08, Enc.Low(0.05), 0.0, 5.0, "Throttle voltage treated as zero. Typical twist grip idle 0.8–0.9 V.", "V", 0.05),
        ParamDef("Throttle", "Throttle high threshold", 0x08, Enc.High(0.05), 0.0, 5.0, "Throttle voltage treated as full. Typical twist grip 4.1–4.3 V.", "V", 0.05),
        ParamDef("Throttle", "Low gear speed", 0x29, Enc.Word(1.0), 0.0, 20000.0, "Speed limit in low gear (raw value as stored — compare with the official app before changing).", step = 10.0),
        ParamDef("Throttle", "Mid gear speed", 0x2A, Enc.Word(1.0), 0.0, 20000.0, "Speed limit in mid gear (raw value as stored — compare with the official app before changing).", step = 10.0),

        ParamDef("Battery", "Rated voltage", 0x17, Enc.Word(0.1), 12.0, 120.0, "Nominal pack voltage. Cannot exceed the controller's factory voltage. Valid after reset.", "V", 0.1, risk = Risk.MEDIUM),
        ParamDef("Battery", "Low-voltage cutoff", 0x1F, Enc.Word(0.1), 10.0, 120.0, "Under-voltage protection point. e.g. 72 V Li-ion ≈ 63 V.", "V", 0.1, risk = Risk.MEDIUM),
        ParamDef("Battery", "High-voltage cutoff", 0x25, Enc.Word(0.1), 10.0, 140.0, "Over-voltage protection point.", "V", 0.1, risk = Risk.MEDIUM),
        ParamDef("Battery", "Empty voltage (0% SOC)", 0x0D, Enc.Word(0.1, true), 0.0, 140.0, "Voltage shown as 0% battery.", "V", 0.1),
        ParamDef("Battery", "Full voltage (100% SOC)", 0x0E, Enc.Word(0.1, true), 0.0, 140.0, "Voltage shown as 100% battery.", "V", 0.1),
        ParamDef("Battery", "Battery capacity", 0x1C, Enc.Word(1.0), 0.0, 1000.0, "Rated pack capacity.", "Ah"),

        ParamDef("Protection", "Motor temp limit", 0x84, Enc.Low(1.0), 40.0, 180.0, "Motor temperature at which the controller cuts power.", "°C", risk = Risk.MEDIUM),
        ParamDef("Protection", "Motor temp restore", 0x84, Enc.High(1.0), 30.0, 170.0, "Motor temperature at which power returns.", "°C", risk = Risk.MEDIUM),
        ParamDef("Protection", "Controller temp limit", 0x85, Enc.Low(1.0), 40.0, 120.0, "MOSFET temperature at which the controller cuts power. Raising this risks the controller.", "°C", risk = Risk.HIGH),
        ParamDef("Protection", "Controller temp restore", 0x85, Enc.High(1.0), 30.0, 110.0, "MOSFET temperature at which power returns.", "°C", risk = Risk.MEDIUM),
    )
}
