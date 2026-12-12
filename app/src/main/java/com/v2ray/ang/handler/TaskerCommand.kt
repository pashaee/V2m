package com.v2ray.ang.handler

import com.v2ray.ang.AppConfig
import com.v2ray.ang.util.LogUtil
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Pure parsing/validation for a Tasker (Locale) plugin bundle.
 *
 * The receiver is exported because Tasker is a third-party app, so a signature permission would break
 * the feature. Instead every fired bundle must carry the token that [com.v2ray.ang.ui.shortcut.TaskerActivity]
 * placed into the plugin configuration at edit time; a broadcast without it is ignored.
 */
internal object TaskerCommand {

    data class Command(val switch: Boolean, val guid: String)

    private const val TOKEN_BYTES = 24

    /**
     * Parses one fired bundle.
     *
     * @return the command to execute, or null when the bundle is unauthenticated or malformed
     */
    fun parse(
        switch: Boolean?,
        guid: String?,
        token: String?,
        expectedToken: String?,
    ): Command? {
        if (expectedToken.isNullOrEmpty()) {
            // No token has ever been provisioned: refuse everything instead of running unauthenticated.
            return null
        }
        if (!tokensEqual(token, expectedToken)) {
            return null
        }
        if (switch == null || guid.isNullOrBlank()) {
            return null
        }
        return Command(switch = switch, guid = guid)
    }

    /** Constant-time comparison; a null/blank token never matches. */
    fun tokensEqual(candidate: String?, expected: String?): Boolean {
        if (candidate.isNullOrEmpty() || expected.isNullOrEmpty()) return false
        return MessageDigest.isEqual(
            candidate.toByteArray(Charsets.UTF_8),
            expected.toByteArray(Charsets.UTF_8),
        )
    }

    /** New random token (hex). Stored once per install; see [TaskerTokenManager]. */
    fun newToken(): String {
        val bytes = ByteArray(TOKEN_BYTES)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(java.util.Locale.US, it) }
    }

    /** True when the token has the shape produced by [newToken]. */
    fun isWellFormed(token: String?): Boolean =
        token != null && token.length == TOKEN_BYTES * 2 && token.all { it in "0123456789abcdef" }
}

/**
 * Stores and reads the Tasker token (settings store, so the UI and the daemon see the same value).
 */
internal object TaskerTokenManager {

    /** Current token, creating one on first use (only the plugin editor does this). */
    fun current(): String {
        val stored = MmkvManager.decodeSettingsString(AppConfig.PREF_TASKER_TOKEN)
        if (TaskerCommand.isWellFormed(stored)) {
            return stored!!
        }
        val created = TaskerCommand.newToken()
        MmkvManager.encodeSettings(AppConfig.PREF_TASKER_TOKEN, created)
        LogUtil.i(AppConfig.TAG, "TaskerTokenManager: token provisioned; existing Tasker actions must be re-saved")
        return created
    }

    /** Read-only check used by the receiver (never provisions a token). */
    fun isValid(token: String?): Boolean {
        val stored = MmkvManager.decodeSettingsString(AppConfig.PREF_TASKER_TOKEN)
        return TaskerCommand.tokensEqual(token, stored)
    }
}
