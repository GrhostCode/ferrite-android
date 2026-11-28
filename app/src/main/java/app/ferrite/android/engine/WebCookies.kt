package app.ferrite.android.engine

import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager

/** Normal WebViews share one cookie jar, so one pending flush covers all of them. */
object WebCookies {
    private val handler = Handler(Looper.getMainLooper())
    private var used = false
    private val flush = Runnable { CookieManager.getInstance().flush() }

    fun enable(): CookieManager = CookieManager.getInstance().also {
        used = true
        it.setAcceptCookie(true)
    }

    fun flushSoon() {
        if (!used) return
        handler.removeCallbacks(flush)
        handler.postDelayed(flush, 500)
    }

    fun flushNow() {
        if (!used) return
        handler.removeCallbacks(flush)
        flush.run()
    }
}
