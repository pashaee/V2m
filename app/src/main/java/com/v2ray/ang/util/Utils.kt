package com.v2ray.ang.util

import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.LocaleList
import android.provider.Settings
import android.util.Base64
import android.util.Patterns
import android.webkit.URLUtil
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import com.v2ray.ang.AppConfig
import com.v2ray.ang.AppConfig.LOOPBACK
import com.v2ray.ang.BuildConfig
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

object Utils {

    private val IPV4_REGEX =
        Regex("^([01]?[0-9]?[0-9]|2[0-4][0-9]|25[0-5])\\.([01]?[0-9]?[0-9]|2[0-4][0-9]|25[0-5])\\.([01]?[0-9]?[0-9]|2[0-4][0-9]|25[0-5])\\.([01]?[0-9]?[0-9]|2[0-4][0-9]|25[0-5])$")
    private val IPV6_REGEX = Regex("^((?:[0-9A-Fa-f]{1,4}))?((?::[0-9A-Fa-f]{1,4}))*::((?:[0-9A-Fa-f]{1,4}))?((?::[0-9A-Fa-f]{1,4}))*|((?:[0-9A-Fa-f]{1,4}))((?::[0-9A-Fa-f]{1,4})){7}$")

    /**
     * Parse a string to an integer with a default value.
     *
     * @param str The string to parse.
     * @param default The default value if parsing fails.
     * @return The parsed integer, or the default value if parsing fails.
     */
    fun parseInt(str: String?, default: Int = 0): Int {
        return str?.toIntOrNull() ?: default
    }

    /**
     * Get text from the clipboard.
     *
     * @param context The context to use.
     * @return The text from the clipboard, or an empty string if an error occurs.
     */
    fun getClipboard(context: Context): String {
        return try {
            val cmb = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cmb.primaryClip?.getItemAt(0)?.text.toString()
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to get clipboard content", e)
            ""
        }
    }

    /**
     * Set text to the clipboard.
     *
     * @param context The context to use.
     * @param content The text to set to the clipboard.
     */
    fun setClipboard(context: Context, content: String) {
        try {
            val cmb = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clipData = ClipData.newPlainText(null, content)
            cmb.setPrimaryClip(clipData)
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to set clipboard content", e)
        }
    }

    /**
     * Decode a base64 encoded string.
     *
     * @param text The base64 encoded string.
     * @return The decoded string, or an empty string if decoding fails.
     */
    fun decode(text: String?): String {
        return tryDecodeBase64(text) ?: text?.trimEnd('=')?.let { tryDecodeBase64(it) }.orEmpty()
    }

    /**
     * Try to decode a base64 encoded string.
     *
     * @param text The base64 encoded string.
     * @return The decoded string, or null if decoding fails.
     */
    private fun tryDecodeBase64(text: String?): String? {
        if (text.isNullOrEmpty()) return null

        try {
            return Base64.decode(text, Base64.NO_WRAP).toString(Charsets.UTF_8)
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to decode standard base64", e)
        }
        try {
            return Base64.decode(text, Base64.NO_WRAP.or(Base64.URL_SAFE)).toString(Charsets.UTF_8)
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to decode URL-safe base64", e)
        }
        return null
    }

    /**
     * Encode a string to base64.
     *
     * @param text The string to encode.
     * @param removePadding
     * @return The base64 encoded string, or an empty string if encoding fails.
     */
    fun encode(text: String, removePadding: Boolean = false): String {
        return try {
            var encoded = Base64.encodeToString(text.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
            if (removePadding) {
                encoded = encoded.trimEnd('=')
            }
            encoded
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to encode text to base64", e)
            ""
        }
    }

    /**
     * Check if a string is a valid IP address.
     *
     * @param value The string to check.
     * @return True if the string is a valid IP address, false otherwise.
     */
    fun isIpAddress(value: String?): Boolean {
        if (value.isNullOrEmpty()) return false

        try {
            var addr = value.trim()
            if (addr.isEmpty()) return false

            // CIDR: the prefix is validated per family below, so "10.0.0.0/99" is rejected (ME-04).
            var prefix: Int? = null
            if (addr.contains("/")) {
                val parts = addr.split("/")
                if (parts.size != 2) return false
                prefix = parts[1].toIntOrNull() ?: return false
                if (prefix < 0) return false
                addr = parts[0]
            }

            addr = stripHostDecorations(addr)
            if (addr.isEmpty()) return false

            val isV4 = isIpv4Address(addr)
            val isV6 = if (isV4) false else isIpv6Address(addr)
            if (!isV4 && !isV6) return false

            val maxPrefix = if (isV6) 128 else 32
            if (prefix != null && prefix !in 0..maxPrefix) return false
            return true
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to validate IP address", e)
            return false
        }
    }

    /**
     * Check if a string is a pure IP address (IPv4 or IPv6).
     *
     * @param value The string to check.
     * @return True if the string is a pure IP address, false otherwise.
     */
    fun isPureIpAddress(value: String): Boolean {
        return isIpv4Address(value) || isIpv6Address(value)
    }

    /**
     * Check if a string is a valid domain name.
     *
     * A valid domain name must not be an IP address and must be a valid URL format.
     *
     * @param input The string to check.
     * @return True if the string is a valid domain name, false otherwise.
     */
    fun isDomainName(input: String?): Boolean {
        if (input.isNullOrEmpty()) return false

        // Must not be an IP address and must be a valid URL format
        return !isPureIpAddress(input) && isValidUrl(input)
    }

    /**
     * Check if a string is a valid IPv4 address.
     *
     * @param value The string to check.
     * @return True if the string is a valid IPv4 address, false otherwise.
     */
    private fun isIpv4Address(value: String): Boolean {
        val parts = value.split('.')
        if (parts.size != 4) return false
        return parts.all { part ->
            part.isNotEmpty() &&
                    part.length <= 3 &&
                    part.all { it in '0'..'9' } &&
                    (part.toIntOrNull() ?: return false) in 0..255
        }
    }

    /**
     * Check if a string is a valid IPv6 address.
     *
     * The textual form is what matters ("::ffff:192.168.173.22" is a valid IPv6 literal even though the
     * platform parses it as IPv4), so the address family is decided by the presence of ':' plus a real parse.
     *
     * @param value The string to check.
     * @return True if the string is a valid IPv6 address, false otherwise.
     */
    private fun isIpv6Address(value: String): Boolean {
        val addr = stripHostDecorations(value)
        if (!addr.contains(':')) return false
        return try {
            InetAddress.getByName(addr)
            true
        } catch (e: Exception) {
            false
        }
    }

    /**
     * Check if a string is a CoreDNS address.
     *
     * @param s The string to check.
     * @return True if the string is a CoreDNS address, false otherwise.
     */
    fun isCoreDNSAddress(s: String): Boolean {
        return s.startsWith("https") ||
                s.startsWith("tcp") ||
                s.startsWith("quic") ||
                s == "localhost"
    }

    /**
     * Check if a string is a valid URL.
     *
     * @param value The string to check.
     * @return True if the string is a valid URL, false otherwise.
     */
    fun isValidUrl(value: String?): Boolean {
        if (value.isNullOrEmpty()) return false

        return try {
            Patterns.WEB_URL.matcher(value).matches() ||
                    Patterns.DOMAIN_NAME.matcher(value).matches() ||
                    URLUtil.isValidUrl(value)
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to validate URL", e)
            false
        }
    }

    /**
     * Open a URI in a browser.
     *
     * @param context The context to use.
     * @param uriString The URI string to open.
     */
    fun openUri(context: Context, uriString: String) {
        try {
            val uri = uriString.toUri()
            context.startActivity(Intent(Intent.ACTION_VIEW, uri))
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to open URI", e)
        }
    }

    /**
     * Generate a UUID.
     *
     * @return A UUID string without dashes.
     */
    fun getUuid(): String {
        return try {
            UUID.randomUUID().toString().replace("-", "")
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to generate UUID", e)
            ""
        }
    }

    /**
     * Decode a "encodeURIComponent" string.
     *
     * @param url The "encodeURIComponent" string.
     * @return The decoded string, or the original string if decoding fails.
     */
    fun decodeURIComponent(url: String): String {
        return try {
            // Decode strictly according to RFC 3986 / encodeURIComponent semantics.
            // '+' is a literal plus and MUST NOT be interpreted as space.
            // Inputs using '+' for spaces are non-conforming and rejected deliberately
            // to avoid cross-language interoperability issues.
            URLDecoder.decode(url.replace("+", "%2B"), Charsets.UTF_8.toString())
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to decode encodeURIComponent", e)
            url
        }
    }

    /**
     * Encode a string to "encodeURIComponent" format.
     * 
     * @param url The string to encode.
     * @return The "encodeURIComponent" encoded string, or the original string if encoding fails.
     */
    fun encodeURIComponent(url: String): String {
        return try {
            // Replace '+' with '%20' to conform to encodeURIComponent semantics.
            URLEncoder.encode(url, Charsets.UTF_8.toString()).replace("+", "%20")
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to encode encodeURIComponent", e)
            url
        }
    }

    /**
     * Read text from an asset file.
     *
     * @param context The context to use.
     * @param fileName The name of the asset file.
     * @return The content of the asset file as a string.
     */
    fun readTextFromAssets(context: Context?, fileName: String): String {
        if (context == null) return ""

        return try {
            context.assets.open(fileName).use { inputStream ->
                inputStream.bufferedReader().use { reader ->
                    reader.readText()
                }
            }
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to read asset file: $fileName", e)
            ""
        }
    }

    /**
     * Get the path to the user asset directory.
     *
     * @param context The context to use.
     * @return The path to the user asset directory.
     */
    fun userAssetPath(context: Context?): String {
        if (context == null) return ""

        return try {
            context.getDir(AppConfig.DIR_ASSETS, Context.MODE_PRIVATE).absolutePath
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to get user asset path", e)
            ""
        }
    }

    /**
     * Get the device ID for XUDP base key.
     *
     * @return The device ID for XUDP base key.
     */
    fun getDeviceIdForXUDPBaseKey(): String {
        return try {
            val androidId = Settings.Secure.ANDROID_ID.toByteArray(Charsets.UTF_8)
            Base64.encodeToString(androidId.copyOf(32), Base64.NO_PADDING.or(Base64.URL_SAFE))
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to generate device ID", e)
            ""
        }
    }

    /**
     * Get the IPv6 address in a formatted string.
     *
     * @param address The IPv6 address.
     * @return The formatted IPv6 address, or the original address if not valid.
     */
    fun getIpv6Address(address: String?): String {
        if (address.isNullOrEmpty()) return ""

        return if (isIpv6Address(address) && !address.contains('[') && !address.contains(']')) {
            "[$address]"
        } else {
            address
        }
    }

    /**
     * Get the system locale.
     *
     * @return The system locale.
     */
    fun getSysLocale(): Locale = LocaleList.getDefault().get(0) ?: Locale.getDefault()

    /**
     * Fix illegal characters in a URL.
     *
     * @param str The URL string.
     * @return The URL string with illegal characters replaced.
     */
    fun fixIllegalUrl(str: String): String {
        return str.replace(" ", "%20")
            .replace("|", "%7C")
    }

    /**
     * Find a random free port.
     *
     * @return A random free port.
     * @throws IOException If no free port is found.
     */
    fun findRandomFreePort(): Int {
        return ServerSocket(0).use { it.localPort }
    }

    /**
     * Check if a string is a valid subscription URL.
     *
     * @param value The string to check.
     * @return True if the string is a valid subscription URL, false otherwise.
     */
    fun isValidSubUrl(value: String?): Boolean {
        if (value.isNullOrEmpty()) return false

        try {
            if (URLUtil.isHttpsUrl(value)) return true
            if (URLUtil.isHttpUrl(value)) {
                if (value.contains(LOOPBACK)) return true

                //Check private ip address
                val uri = URI(fixIllegalUrl(value))
                if (isIpAddress(uri.host)) {
                    AppConfig.PRIVATE_IP_LIST.forEach {
                        if (isIpInCidr(uri.host, it)) return true
                    }
                }
            }
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to validate subscription URL", e)
        }
        return false
    }

    /**
     * Registers an internal (app-only) broadcast receiver.
     *
     * The control channel carries commands such as MSG_STATE_STOP / MSG_STATE_RESTART, so it must not be
     * reachable from other applications. On API 33+ the receiver is registered as NOT_EXPORTED; on older
     * releases the signature-level [AppConfig.PERMISSION_INTERNAL] is enforced by the framework instead
     * (dynamic receivers are exported by default before API 33).
     *
     * @param context The context used for registration.
     * @param receiver The receiver to register.
     * @param filter The intent filter.
     */
    fun registerInternalReceiver(context: Context, receiver: BroadcastReceiver, filter: IntentFilter) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        } else {
            // Before API 33 a dynamically registered receiver is exported by default, so the
            // signature-level permission is what keeps other applications out.
            @Suppress("UnspecifiedRegisterReceiverFlag")
            context.registerReceiver(receiver, filter, AppConfig.PERMISSION_INTERNAL, null)
        }
    }

    /**
     * Get the receiver flags based on the Android version.
     *
     * @return The receiver flags.
     * @deprecated The control channel must not be exported; use [registerInternalReceiver].
     */
    @Deprecated("Use registerInternalReceiver", ReplaceWith("registerInternalReceiver(context, receiver, filter)"))
    fun receiverFlags(): Int = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        ContextCompat.RECEIVER_EXPORTED
    } else {
        ContextCompat.RECEIVER_NOT_EXPORTED
    }

    /**
     * Checks whether the bundled core is Xray.
     *
     * Kept for diagnostics: runtime decisions (for example which inbounds to generate) must not depend on
     * the application id, they inspect the actual configuration instead.
     */
    fun isXray(): Boolean = BuildConfig.APPLICATION_ID.startsWith("com.v2ray.ang")

    /**
     * Converts an InetAddress to its long representation
     *
     * @param ip The InetAddress to convert
     * @return The long representation of the IP address
     */
    private fun inetAddressToLong(ip: InetAddress): Long {
        val bytes = ip.address
        var result: Long = 0
        for (i in bytes.indices) {
            result = result shl 8 or (bytes[i].toInt() and 0xff).toLong()
        }
        return result
    }

    /**
     * Check if an IP address is within a CIDR range
     *
     * @param ip The IP address to check
     * @param cidr The CIDR notation range (e.g., "192.168.1.0/24")
     * @return True if the IP is within the CIDR range, false otherwise
     */
    fun isIpInCidr(ip: String, cidr: String): Boolean {
        return try {
            val parts = cidr.split("/")
            if (parts.size != 2) return false
            val prefixLength = parts[1].toIntOrNull() ?: return false

            val ipAddress = InetAddress.getByName(stripHostDecorations(ip))
            val networkAddress = InetAddress.getByName(stripHostDecorations(parts[0]))

            val ipBytes = ipAddress.address
            val networkBytes = networkAddress.address
            // Families must match: a v4 address can never be inside a v6 prefix (or vice versa).
            if (ipBytes.size != networkBytes.size) return false
            if (prefixLength !in 0..(ipBytes.size * 8)) return false

            var bits = prefixLength
            for (index in ipBytes.indices) {
                if (bits <= 0) break
                val mask = if (bits >= 8) 0xFF else (0xFF shl (8 - bits)) and 0xFF
                if ((ipBytes[index].toInt() and mask) != (networkBytes[index].toInt() and mask)) return false
                bits -= 8
            }
            true
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to check if IP is in CIDR", e)
            false
        }
    }

    /** IPv6 counterparts of [AppConfig.PRIVATE_IP_LIST] (ULA, link-local, loopback, unspecified). */
    private val PRIVATE_IPV6_CIDRS = listOf(
        "::/128",
        "::1/128",
        "fe80::/10",
        "fc00::/7",
    )

    /**
     * True for loopback, RFC1918/ULA, link-local and multicast addresses of **both** families.
     *
     * A dual-stack check matters in Iran: a poisoned AAAA answer (ULA or link-local) would otherwise pass as a
     * "public" address and be pinned for a public domain.
     */
    fun isPrivateAddress(ip: String): Boolean {
        if (!isIpAddress(ip)) return true
        val bare = stripHostDecorations(ip)
        if (AppConfig.PRIVATE_IP_LIST.any { isIpInCidr(bare, it) }) return true
        if (!bare.contains(':')) return false
        return PRIVATE_IPV6_CIDRS.any { isIpInCidr(bare, it) } ||
                isIpInCidr(bare, "ff00::/8")
    }

    /**
     * Removes a `[v6]` wrapper and a trailing `:port` so a host field can be validated.
     */
    internal fun stripHostDecorations(value: String): String {
        var addr = value.trim()
        if (addr.startsWith("[")) {
            val end = addr.indexOf(']')
            if (end > 0) {
                val bracketed = addr.substring(1, end)
                val rest = addr.substring(end + 1)
                if (rest.isEmpty() || rest.startsWith(":")) addr = bracketed
            }
        }
        if (addr.count { it == ':' } == 1 && addr.substringAfterLast(':').toIntOrNull() != null) {
            addr = addr.substringBeforeLast(':')
        }
        return addr
    }

    /**
     * A value usable as a `server`/`host` field: a hostname or an address, never a CIDR block.
     *
     * The hostname check is deliberately pure (regex, not `android.util.Patterns`) so the rule is identical in
     * the app and in JVM tests.
     */
    fun isHostFieldValid(value: String): Boolean {
        if (value.isBlank() || value.contains("/")) return false
        if (isIpAddress(value)) return true
        val bare = stripHostDecorations(value)
        return HOSTNAME_REGEX.matches(bare) && (bare.contains('.') || bare.equals("localhost", ignoreCase = true))
    }

    /** RFC 1123 label syntax (no spaces, no empty labels). */
    private val HOSTNAME_REGEX = Regex("^[A-Za-z0-9]([A-Za-z0-9-]{0,61}[A-Za-z0-9])?(\\.[A-Za-z0-9]([A-Za-z0-9-]{0,61}[A-Za-z0-9])?)*$")

    /**
     * Format a timestamp (milliseconds since epoch) into a date string.
     * Returns empty string for null or non-positive timestamps.
     * @param ts timestamp in milliseconds or null
     * @param pattern SimpleDateFormat pattern, default "yyyy-MM-dd HH:mm"
     */
    fun formatTimestamp(ts: Long?, pattern: String = "yyyy-MM-dd HH:mm", locale: Locale = Locale.getDefault()): String {
        if (ts == null || ts <= 0L) return ""
        return try {
            val sdf = SimpleDateFormat(pattern, locale)
            sdf.format(Date(ts))
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to format timestamp", e)
            ""
        }
    }
}
