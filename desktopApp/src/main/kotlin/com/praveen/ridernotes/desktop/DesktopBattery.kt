package com.praveen.ridernotes.desktop

import com.sun.jna.Function
import com.sun.jna.Memory
import com.sun.jna.Platform

object DesktopBattery {
    const val recordingBlocked = "Battery low and hence cannot record now."
    const val attachmentBlocked = "Battery low. Connect a charger to add an attachment."

    private val getPowerStatus by lazy {
        Function.getFunction("kernel32", "GetSystemPowerStatus", Function.ALT_CONVENTION)
    }

    fun lowPercent(): Int? {
        if (!Platform.isWindows()) return null
        return runCatching {
            Memory(12).use { status ->
                if (getPowerStatus.invokeInt(arrayOf(status)) == 0) return@use null
                val ac = status.getByte(0).toInt() and 0xff
                val batteryFlag = status.getByte(1).toInt() and 0xff
                val percent = status.getByte(2).toInt() and 0xff
                percent.takeIf { ac == 0 && batteryFlag and 0x80 == 0 && it in 0..9 }
            }
        }.getOrNull()
    }
}
