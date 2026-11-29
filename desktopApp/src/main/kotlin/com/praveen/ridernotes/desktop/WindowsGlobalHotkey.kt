package com.praveen.ridernotes.desktop

import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinUser
import java.awt.EventQueue
import java.awt.event.KeyEvent
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** System-wide Ctrl+Alt+N shortcut, including while Rider Notes is minimized. */
class WindowsGlobalHotkey(
    private val onMediaNote: () -> Unit
) : AutoCloseable {
    @Volatile
    private var running = false
    private var worker: Thread? = null

    fun install(): Boolean {
        if (!isSupported() || worker != null) return false
        val ready = CountDownLatch(1)
        val registered = AtomicBoolean(false)
        running = true
        worker = Thread({
            val user32 = User32.INSTANCE
            val succeeded = user32.RegisterHotKey(
                null,
                HOTKEY_ID,
                WinUser.MOD_CONTROL or WinUser.MOD_ALT,
                KeyEvent.VK_N
            )
            registered.set(succeeded)
            ready.countDown()
            if (!succeeded) {
                running = false
                return@Thread
            }
            val message = WinUser.MSG()
            try {
                while (running) {
                    while (user32.PeekMessage(message, null, 0, 0, REMOVE_MESSAGE)) {
                        if (message.message == WinUser.WM_HOTKEY &&
                            message.wParam.toInt() == HOTKEY_ID
                        ) {
                            EventQueue.invokeLater(onMediaNote)
                        }
                    }
                    Thread.sleep(POLL_INTERVAL_MS)
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } finally {
                user32.UnregisterHotKey(null, HOTKEY_ID)
            }
        }, "rider-notes-global-hotkey").apply {
            isDaemon = true
            start()
        }
        if (!ready.await(REGISTER_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
            close()
            return false
        }
        if (!registered.get()) worker = null
        return registered.get()
    }

    override fun close() {
        running = false
        worker?.interrupt()
        runCatching { worker?.join(1_000) }
        worker = null
    }

    companion object {
        const val DISPLAY_SHORTCUT = "Ctrl+Alt+N"
        private const val HOTKEY_ID = 0x524E
        private const val REMOVE_MESSAGE = 0x0001
        private const val POLL_INTERVAL_MS = 25L
        private const val REGISTER_TIMEOUT_SECONDS = 2L

        fun isSupported(): Boolean =
            System.getProperty("os.name").startsWith("Windows", ignoreCase = true)
    }
}
