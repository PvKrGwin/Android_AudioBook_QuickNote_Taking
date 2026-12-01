package com.praveen.ridernotes.desktop

import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Platform
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.WinBase
import com.sun.jna.platform.win32.WinNT
import com.sun.jna.ptr.IntByReference
import com.sun.jna.win32.StdCallLibrary
import java.io.File

internal object WindowsCloudFiles {
    data class Placeholder(val inSync: Boolean, val fileId: Long, val syncRootId: Long)

    private interface CloudFilesApi : StdCallLibrary {
        fun CfGetPlaceholderInfo(
            file: WinNT.HANDLE,
            infoClass: Int,
            buffer: Memory,
            length: Int,
            returnedLength: IntByReference
        ): Int
    }

    private val api by lazy {
        if (Platform.isWindows()) {
            runCatching { Native.load("cldapi", CloudFilesApi::class.java) }.getOrNull()
        } else null
    }

    fun placeholder(file: File): Placeholder? {
        val cloudApi = api ?: return null
        return runCatching {
            val kernel = Kernel32.INSTANCE
            val handle = kernel.CreateFile(
                file.absolutePath, WinNT.FILE_READ_ATTRIBUTES,
                WinNT.FILE_SHARE_READ or WinNT.FILE_SHARE_WRITE or WinNT.FILE_SHARE_DELETE,
                null, WinNT.OPEN_EXISTING, 0, null
            )
            if (handle == null || handle == WinBase.INVALID_HANDLE_VALUE) return null
            try {
                Memory(8192L).use { info ->
                    val written = IntByReference()
                    val result = cloudApi.CfGetPlaceholderInfo(handle, BASIC_INFO, info, info.size().toInt(), written)
                    if (result != 0 || written.value < BASIC_HEADER_SIZE) return null
                    // CF_PLACEHOLDER_BASIC_INFO begins with two enums and two 64-bit file IDs.
                    val fileId = info.getLong(8)
                    val syncRootId = info.getLong(16)
                    if (syncRootId == 0L) return null
                    Placeholder(info.getInt(4) == IN_SYNC, fileId, syncRootId)
                }
            } finally {
                kernel.CloseHandle(handle)
            }
        }.getOrNull()
    }

    fun isOnlineOnly(file: File): Boolean {
        if (!Platform.isWindows()) return false
        return runCatching {
            val flags = Kernel32.INSTANCE.GetFileAttributes(file.absolutePath)
            flags != -1 && flags and RECALL_ON_DATA_ACCESS != 0 && flags and REPARSE_POINT != 0
        }.getOrDefault(false)
    }

    private const val BASIC_INFO = 0
    private const val BASIC_HEADER_SIZE = 28
    private const val IN_SYNC = 1
    private const val RECALL_ON_DATA_ACCESS = 0x00400000
    private const val REPARSE_POINT = 0x00000400
}
