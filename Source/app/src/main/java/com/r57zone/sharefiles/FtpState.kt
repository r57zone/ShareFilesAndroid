package com.r57zone.sharefiles

import android.os.Handler
import android.os.Looper
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Process-wide, actual state of the FTP server. Set exclusively by [FtpService]
 * after the server has really been started or stopped. If the process restarts,
 * the state is automatically "off" – just like the server itself.
 */
object FtpState {
    @Volatile
    var running: Boolean = false
        private set

    @Volatile
    var port: Int = 0
        private set

    /** Last error message of a failed start (null = no error). */
    @Volatile
    var lastError: String? = null
        private set

    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())

    fun set(running: Boolean, port: Int, error: String?) {
        this.running = running
        this.port = if (running) port else 0
        this.lastError = error
        main.post { listeners.forEach { it() } }
    }

    fun addListener(l: () -> Unit) {
        listeners.add(l)
    }

    fun removeListener(l: () -> Unit) {
        listeners.remove(l)
    }
}
