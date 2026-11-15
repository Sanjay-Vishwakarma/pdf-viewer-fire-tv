package com.ippo561.firetvpdfviewer

import android.os.Handler
import android.os.Looper
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/** Shared executors so disk work never runs on the UI thread. */
object Threads {
    val main: Handler = Handler(Looper.getMainLooper())

    /** Single background thread for storage scanning and preference writes. */
    val io: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "pdf-io").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY - 1
        }
    }
}
