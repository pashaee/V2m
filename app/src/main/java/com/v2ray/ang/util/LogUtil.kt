package com.v2ray.ang.util

import android.util.Log
import com.v2ray.ang.AppConfig
import com.v2ray.ang.handler.MmkvManager
import java.security.MessageDigest
import java.util.Locale

object LogUtil {

    private const val DEFAULT_LEVEL = "warning"
    private const val CACHE_UNSET = Int.MIN_VALUE

    @Volatile
    private var cachedMinPriority: Int = CACHE_UNSET

    private fun parsePriority(level: String?): Int {
        return when ((level ?: DEFAULT_LEVEL).lowercase(Locale.US)) {
            "verbose" -> Log.VERBOSE
            "debug" -> Log.DEBUG
            "info" -> Log.INFO
            "warn", "warning" -> Log.WARN
            "error" -> Log.ERROR
            "none", "off" -> Int.MAX_VALUE
            else -> Log.WARN
        }
    }

    @Suppress("unused")
    fun refreshLogLevel() {
        cachedMinPriority = parsePriority(readConfiguredLevel())
    }

    /**
     * Reads the configured level without ever throwing.
     *
     * Logging must not crash the app: this runs before MMKV is initialised (Application start) and on plain JVMs
     * where the store is unavailable, so any failure falls back to [DEFAULT_LEVEL].
     */
    private fun readConfiguredLevel(): String? {
        return try {
            MmkvManager.decodeSettingsString(AppConfig.PREF_LOGLEVEL, DEFAULT_LEVEL)
        } catch (e: Throwable) {
            DEFAULT_LEVEL
        }
    }

    private fun minPriority(): Int {
        val cached = cachedMinPriority
        if (cached != CACHE_UNSET) {
            return cached
        }

        return synchronized(this) {
            val current = cachedMinPriority
            if (current != CACHE_UNSET) {
                current
            } else {
                parsePriority(readConfiguredLevel()).also {
                    cachedMinPriority = it
                }
            }
        }
    }

    private fun isEnabled(priority: Int): Boolean {
        return priority >= minPriority()
    }

    private fun log(priority: Int, tag: String, message: String, throwable: Throwable? = null) {
        if (!isEnabled(priority)) return

        when {
            throwable == null -> Log.println(priority, tag, message)
            priority >= Log.ERROR -> Log.e(tag, message, throwable)
            priority == Log.WARN -> Log.w(tag, message, throwable)
            priority == Log.INFO -> Log.i(tag, message, throwable)
            priority == Log.DEBUG -> Log.d(tag, message, throwable)
            else -> Log.v(tag, message, throwable)
        }
    }

    fun d(tag: String = AppConfig.TAG, message: String) = log(Log.DEBUG, tag, message)
    fun i(tag: String = AppConfig.TAG, message: String) = log(Log.INFO, tag, message)
    fun w(tag: String = AppConfig.TAG, message: String) = log(Log.WARN, tag, message)
    fun e(tag: String = AppConfig.TAG, message: String) = log(Log.ERROR, tag, message)

    fun d(tag: String = AppConfig.TAG, message: String, throwable: Throwable) = log(Log.DEBUG, tag, message, throwable)
    fun i(tag: String = AppConfig.TAG, message: String, throwable: Throwable) = log(Log.INFO, tag, message, throwable)
    fun w(tag: String = AppConfig.TAG, message: String, throwable: Throwable) = log(Log.WARN, tag, message, throwable)
    fun e(tag: String = AppConfig.TAG, message: String, throwable: Throwable) = log(Log.ERROR, tag, message, throwable)

    /**
     * Renders a URI that may carry credentials as `scheme://host#<hash8>`.
     *
     * Share links (`vmess://<base64>`) have no usable host and their authority *is* the secret, so the
     * authority is only printed when it looks like a host (see [isHostLike]); userinfo is always stripped.
     * The short hash keeps two log lines comparable without exposing anything.
     */
    fun redactUri(raw: String?): String {
        if (raw.isNullOrBlank()) return "<empty>"
        val trimmed = raw.trim()
        val scheme = trimmed.substringBefore("://", "").lowercase(Locale.US)
        val rest = if (trimmed.contains("://")) trimmed.substringAfter("://") else trimmed
        val authority = rest.substringBefore('/').substringBefore('?').substringBefore('#')
        val host = authority.substringAfterLast('@')
            .substringBefore('/')
            .takeIf(::isHostLike)
        val prefix = if (scheme.isEmpty()) "redacted" else "$scheme://"
        return prefix + (host ?: "redacted") + "#" + shortHash(trimmed)
    }

    private fun shortHash(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        return digest.take(4).joinToString("") { "%02x".format(Locale.US, it) }
    }

    /**
     * Hostnames, IPv4 and bracketed IPv6 only.
     *
     * Requiring a dot or a colon is what keeps base64 share payloads (`vmess://...`) out: the base64
     * alphabet contains neither, so a payload can never pass this check even when it is short.
     */
    private fun isHostLike(value: String): Boolean =
        value.isNotEmpty() &&
                value.length <= 64 &&
                value.all { it.isLetterOrDigit() || it in ".-_:[]" } &&
                (value.contains('.') || value.contains(':') || value == "localhost")
}
