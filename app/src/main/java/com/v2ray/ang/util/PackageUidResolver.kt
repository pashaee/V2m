package com.v2ray.ang.util

import android.content.Context
import android.content.pm.PackageManager
import android.os.Process
import com.v2ray.ang.AppConfig
import java.util.concurrent.ConcurrentHashMap

object PackageUidResolver {

    // In-process cache to avoid resolving the same package UID repeatedly.
    private val packageUidCache = ConcurrentHashMap<String, String>()

    /** Packages the last resolution could not find (ME-01: the editor shows these instead of silently dropping them). */
    private val unresolvedPackages = ConcurrentHashMap.newKeySet<String>()

    val packageUidMap: Map<String, String>
        get() = packageUidCache

    /** Names that could not be resolved in this process (work-profile packages, uninstalled apps, typos). */
    fun unresolved(): Set<String> = unresolvedPackages.toSet()

    fun packageNamesToUids(context: Context, packageNames: List<String>): List<String> {
        return packageNames.mapNotNull { pkg -> resolve(context, pkg) }
    }

    /**
     * Resolves one package to its UID **for the current user** (ME-01).
     *
     * `getPackageUid` only answers for user 0, so a work-profile app (user 10/11/…) was silently dropped from the
     * per-app proxy list — the rule then matched nothing and the app bypassed the tunnel. `getPackageUidAsUser`
     * with the current uid range fixes that; the Android uid layout is `userId * 100_000 + appId`.
     */
    fun resolve(context: Context, packageName: String): String? {
        packageUidCache[packageName]?.let { return it }
        return resolveUid(context, packageName)?.also { uid ->
            packageUidCache[packageName] = uid
            unresolvedPackages.remove(packageName)
        }
    }

    fun uidsToPackageNames(uids: List<String>): List<String> {
        if (uids.isEmpty()) return emptyList()
        return packageUidCache.filterValues { it in uids }.keys.toList()
    }

    fun uidToPackageName(uid: String): String? {
        return packageUidCache.entries.firstOrNull { it.value == uid }?.key
    }

    /** The Android user id the app currently runs as (0 for the owner, 10+ for a work profile). */
    fun currentUserId(): Int = userIdForUid(Process.myUid())

    /**
     * Android uid layout: `userId * 100_000 + appId`. Pure so the mapping is testable on a JVM.
     */
    fun userIdForUid(uid: Int): Int = if (uid < 0) 0 else uid / 100_000

    private fun resolveUid(context: Context, packageName: String): String? {
        // Special token for connections whose UID cannot be resolved (mapped to -1)
        if (packageName == AppConfig.UNIDENTIFIED_PACKAGE) {
            val uid = "-1"
            LogUtil.d(AppConfig.TAG, "Special package: $packageName -> UID: $uid")
            return uid
        }

        val userId = currentUserId()
        return try {
            // ME-01: prefer the per-user API so a work-profile package resolves to its own uid. It is looked up
            // reflectively because the method is not part of every compileSdk's public surface; when it is missing
            // the legacy call is used (owner user only) and the package is still reported if it cannot be found.
            val uid = userScopedUid(context, packageName, userId)
                ?: @Suppress("DEPRECATION") context.packageManager.getPackageUid(packageName, 0)
            LogUtil.d(AppConfig.TAG, "Package: $packageName (user $userId) -> UID: $uid")
            uid.toString()
        } catch (_: PackageManager.NameNotFoundException) {
            unresolvedPackages.add(packageName)
            LogUtil.w(
                AppConfig.TAG,
                "Package not found for user $userId: $packageName (kept visible in the editor, not applied)"
            )
            null
        }
    }

    /** `PackageManager.getPackageUidAsUser(pkg, userId)`, or `null` when the runtime does not expose it. */
    private fun userScopedUid(context: Context, packageName: String, userId: Int): Int? = try {
        val method = PackageManager::class.java.getMethod(
            "getPackageUidAsUser",
            String::class.java,
            Int::class.javaPrimitiveType
        )
        (method.invoke(context.packageManager, packageName, userId) as? Int)
            ?: (method.invoke(context.packageManager, packageName, 0, userId) as? Int)
    } catch (_: Exception) {
        null
    }
}

