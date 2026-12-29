package com.parallelspace.parallel_space

import android.Manifest
import android.annotation.SuppressLint
import android.app.AppOpsManager
import android.content.Context
import android.content.pm.PackageManager
import android.location.Address
import android.location.Geocoder
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Looper
import android.os.Process
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import rikka.shizuku.Shizuku
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 开发者选项模拟定位状态检测、Shizuku/Root 授权、真实当前定位读取与中文地名地理编码。
 */
object MockLocationHelper {
    private const val REAL_CACHE_PREFS = "real_location_cache"
    private const val REQ_MOCK_SHIZUKU = 4128

    fun isDevOptionsEnabled(ctx: Context): Boolean = try {
        Settings.Global.getInt(ctx.contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1
    } catch (_: Throwable) {
        false
    }

    fun isMockAppSelected(ctx: Context): Boolean = try {
        val ops = ctx.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = if (Build.VERSION.SDK_INT >= 29) {
            ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_MOCK_LOCATION, Process.myUid(), ctx.packageName)
        } else {
            @Suppress("DEPRECATION")
            ops.checkOpNoThrow(AppOpsManager.OPSTR_MOCK_LOCATION, Process.myUid(), ctx.packageName)
        }
        mode == AppOpsManager.MODE_ALLOWED
    } catch (_: Throwable) {
        false
    }

    fun hasLocationPermission(ctx: Context): Boolean =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun isLocationEnabled(ctx: Context): Boolean = try {
        val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        if (Build.VERSION.SDK_INT >= 28) {
            lm.isLocationEnabled
        } else {
            lm.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
                lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
        }
    } catch (_: Throwable) {
        false
    }

    fun mockEnvironmentStatus(ctx: Context): Map<String, Any?> {
        val last = MockLocationService.lastState(ctx)
        return mapOf(
            "devOptionsEnabled" to isDevOptionsEnabled(ctx),
            "mockAppSelected" to isMockAppSelected(ctx),
            "locationPermGranted" to hasLocationPermission(ctx),
            "gpsEnabled" to isLocationEnabled(ctx),
            "serviceRunning" to MockLocationService.isActive(),
            "lastError" to MockLocationService.lastError,
            "lastMock" to last,
            "wirelessAdbConnected" to WirelessAdbEngine.isConnected(),
            "wirelessAdbPaired" to WirelessAdbEngine.isPaired(ctx),
            "shizukuInstalled" to A11yKeeper.shizukuInstalled(ctx),
            "shizukuRunning" to A11yKeeper.shizukuRunning(),
            "shizukuGranted" to A11yKeeper.shizukuGranted(),
            "rootAvailable" to A11yKeeper.rootAvailable(),
            "adbCommand" to "adb shell appops set ${ctx.packageName} android:mock_location allow",
        )
    }

    fun grantMockViaWirelessAdb(ctx: Context): String {
        val res = WirelessAdbEngine.runArgv(
            ctx,
            arrayOf("appops", "set", ctx.packageName, "android:mock_location", "allow"),
        )
        val detail = res.stderr.ifBlank { res.stdout }
        return if (isMockAppSelected(ctx)) "ok" else "error:${detail.ifBlank { "授权未生效" }.take(200)}"
    }

    fun grantMockViaShizuku(ctx: Context, onAsync: (String) -> Unit): String {
        if (!A11yKeeper.shizukuInstalled(ctx)) return "not_installed"
        if (!A11yKeeper.shizukuRunning()) return "not_running"
        if (A11yKeeper.shizukuGranted()) return runShizukuMock(ctx)
        return try {
            val l = object : Shizuku.OnRequestPermissionResultListener {
                override fun onRequestPermissionResult(requestCode: Int, grantResult: Int) {
                    if (requestCode != REQ_MOCK_SHIZUKU) return
                    Shizuku.removeRequestPermissionResultListener(this)
                    onAsync(if (grantResult == PackageManager.PERMISSION_GRANTED) runShizukuMock(ctx) else "denied")
                }
            }
            Shizuku.addRequestPermissionResultListener(l)
            Shizuku.requestPermission(REQ_MOCK_SHIZUKU)
            "requested"
        } catch (t: Throwable) {
            "error:${t.message}"
        }
    }

    private fun runShizukuMock(ctx: Context): String = try {
        val m = Shizuku::class.java.getDeclaredMethod(
            "newProcess",
            Array<String>::class.java,
            Array<String>::class.java,
            String::class.java,
        )
        m.isAccessible = true
        val p = m.invoke(
            null,
            arrayOf("appops", "set", ctx.packageName, "android:mock_location", "allow"),
            null,
            null,
        ) as java.lang.Process
        p.waitFor()
        val err = p.errorStream.bufferedReader().readText()
        if (isMockAppSelected(ctx)) "ok" else "error:${err.ifBlank { "授权未生效" }.take(200)}"
    } catch (t: Throwable) {
        "error:${t.message}"
    }

    fun grantMockViaRoot(ctx: Context): String = try {
        val p = Runtime.getRuntime().exec(
            arrayOf("su", "-c", "appops set ${ctx.packageName} android:mock_location allow"),
        )
        p.waitFor()
        val err = p.errorStream.bufferedReader().readText()
        if (isMockAppSelected(ctx)) "ok" else "error:${err.ifBlank { "授权未生效" }.take(200)}"
    } catch (t: Throwable) {
        "error:${t.message}"
    }

    private fun isMockLocation(loc: Location): Boolean = if (Build.VERSION.SDK_INT >= 31) {
        loc.isMock
    } else {
        @Suppress("DEPRECATION")
        loc.isFromMockProvider
    }

    private fun saveRealCache(ctx: Context, loc: Location) {
        if (!loc.latitude.isFinite() || !loc.longitude.isFinite()) return
        ctx.getSharedPreferences(REAL_CACHE_PREFS, Context.MODE_PRIVATE).edit {
            putLong("lat", java.lang.Double.doubleToRawLongBits(loc.latitude))
            putLong("lng", java.lang.Double.doubleToRawLongBits(loc.longitude))
            putLong("alt", java.lang.Double.doubleToRawLongBits(if (loc.hasAltitude()) loc.altitude else 35.0))
            putFloat("acc", if (loc.hasAccuracy()) loc.accuracy else 20f)
            putLong("ts", System.currentTimeMillis())
        }
    }

    private fun readRealCache(ctx: Context): Map<String, Any?>? {
        val p = ctx.getSharedPreferences(REAL_CACHE_PREFS, Context.MODE_PRIVATE)
        if (!p.contains("lat")) return null
        val lat = java.lang.Double.longBitsToDouble(p.getLong("lat", 0))
        val lng = java.lang.Double.longBitsToDouble(p.getLong("lng", 0))
        if (!lat.isFinite() || !lng.isFinite() || Math.abs(lat) > 90 || Math.abs(lng) > 180) return null
        return mapOf(
            "r" to "ok",
            "lat" to lat,
            "lng" to lng,
            "altitude" to java.lang.Double.longBitsToDouble(p.getLong("alt", java.lang.Double.doubleToRawLongBits(35.0))),
            "accuracy" to p.getFloat("acc", 20f).toDouble(),
            "cached" to true,
        )
    }

    @SuppressLint("MissingPermission")
    fun getCurrentRealLocation(ctx: Context): Map<String, Any?> {
        if (!hasLocationPermission(ctx)) {
            return mapOf("r" to "need_permission")
        }
        val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val providers = buildList {
            if (Build.VERSION.SDK_INT >= 31) add(LocationManager.FUSED_PROVIDER)
            add(LocationManager.NETWORK_PROVIDER)
            add(LocationManager.GPS_PROVIDER)
            add(LocationManager.PASSIVE_PROVIDER)
        }

        var latestNonMock: Location? = null
        for (p in providers) {
            try {
                val loc = lm.getLastKnownLocation(p) ?: continue
                if (isMockLocation(loc)) continue
                if (latestNonMock == null || loc.time > latestNonMock.time) {
                    latestNonMock = loc
                }
            } catch (_: Throwable) {
            }
        }

        if (MockLocationService.isActive()) {
            if (latestNonMock != null) {
                saveRealCache(ctx, latestNonMock)
                return mapOf(
                    "r" to "ok",
                    "lat" to latestNonMock.latitude,
                    "lng" to latestNonMock.longitude,
                    "altitude" to if (latestNonMock.hasAltitude()) latestNonMock.altitude else 35.0,
                    "accuracy" to if (latestNonMock.hasAccuracy()) latestNonMock.accuracy.toDouble() else 20.0,
                    "cached" to true,
                )
            }
            return readRealCache(ctx) ?: mapOf("r" to "unavailable")
        }

        val now = System.currentTimeMillis()
        if (latestNonMock != null && now - latestNonMock.time <= 120_000L) {
            saveRealCache(ctx, latestNonMock)
            return mapOf(
                "r" to "ok",
                "lat" to latestNonMock.latitude,
                "lng" to latestNonMock.longitude,
                "altitude" to if (latestNonMock.hasAltitude()) latestNonMock.altitude else 35.0,
                "accuracy" to if (latestNonMock.hasAccuracy()) latestNonMock.accuracy.toDouble() else 20.0,
                "cached" to false,
            )
        }

        if (isLocationEnabled(ctx)) {
            val fresh = fetchSingleRealLocation(ctx, lm)
            if (fresh != null && !isMockLocation(fresh)) {
                saveRealCache(ctx, fresh)
                return mapOf(
                    "r" to "ok",
                    "lat" to fresh.latitude,
                    "lng" to fresh.longitude,
                    "altitude" to if (fresh.hasAltitude()) fresh.altitude else 35.0,
                    "accuracy" to if (fresh.hasAccuracy()) fresh.accuracy.toDouble() else 20.0,
                    "cached" to false,
                )
            }
        }

        if (latestNonMock != null) {
            saveRealCache(ctx, latestNonMock)
            return mapOf(
                "r" to "ok",
                "lat" to latestNonMock.latitude,
                "lng" to latestNonMock.longitude,
                "altitude" to if (latestNonMock.hasAltitude()) latestNonMock.altitude else 35.0,
                "accuracy" to if (latestNonMock.hasAccuracy()) latestNonMock.accuracy.toDouble() else 20.0,
                "cached" to true,
            )
        }
        return readRealCache(ctx) ?: mapOf("r" to "unavailable")
    }

    /** 实测各系统测试定位通道是否同步写入、时效新鲜且距离目标点在允许范围内。 */
    @SuppressLint("MissingPermission")
    fun verifyMockLocation(ctx: Context, targetLat: Double, targetLng: Double): Map<String, Any?> {
        val active = MockLocationService.isActive()
        val mockAppOk = isMockAppSelected(ctx)
        val permOk = hasLocationPermission(ctx)
        val gpsOk = isLocationEnabled(ctx)
        val validTarget = CloneLocationPolicy.isValidCoords(targetLat, targetLng)
        val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val now = System.currentTimeMillis()
        val providerRows = ArrayList<Map<String, Any?>>()
        var syncedCount = 0
        var minDist: Double? = null

        for (p in MockLocationService.expectedProviders()) {
            var loc: Location? = null
            if (permOk) {
                loc = try {
                    lm.getLastKnownLocation(p)
                } catch (_: Throwable) {
                    null
                }
            }
            val isMock = loc != null && isMockLocation(loc)
            val ageMs = if (loc != null) (now - loc.time).coerceAtLeast(0L) else null
            val dist = if (loc != null && validTarget) {
                RoutePhysicsEngine.distanceMeters(targetLat, targetLng, loc.latitude, loc.longitude)
            } else {
                null
            }
            if (dist != null && isMock && (minDist == null || dist < minDist)) {
                minDist = dist
            }
            val synced = loc != null && isMock &&
                (!validTarget || (dist != null && dist <= 120.0)) &&
                (ageMs != null && ageMs <= 15_000L)
            if (synced) syncedCount++
            providerRows += mapOf(
                "provider" to p,
                "hasLocation" to (loc != null),
                "isMock" to isMock,
                "synced" to synced,
                "distanceMeters" to dist,
                "ageMs" to ageMs,
                "lat" to loc?.latitude,
                "lng" to loc?.longitude,
            )
        }

        val totalCount = providerRows.size
        val verdict = when {
            !mockAppOk -> "not_mock_app"
            !permOk -> "no_permission"
            !gpsOk -> "gps_off"
            !active -> "not_running"
            syncedCount > 0 -> "ok"
            else -> "unsynced"
        }
        return mapOf(
            "verdict" to verdict,
            "active" to active,
            "mockAppSelected" to mockAppOk,
            "locationPermGranted" to permOk,
            "gpsEnabled" to gpsOk,
            "syncedCount" to syncedCount,
            "totalCount" to totalCount,
            "minDistanceMeters" to minDist,
            "lastError" to MockLocationService.lastError,
            "providers" to providerRows,
        )
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun fetchSingleRealLocation(ctx: Context, lm: LocationManager): Location? {
        val candidates = buildList {
            if (Build.VERSION.SDK_INT >= 31) add(LocationManager.FUSED_PROVIDER)
            add(LocationManager.NETWORK_PROVIDER)
            add(LocationManager.GPS_PROVIDER)
        }
        val chosen = candidates.firstOrNull { p ->
            try {
                lm.isProviderEnabled(p)
            } catch (_: Throwable) {
                false
            }
        } ?: return null

        val latch = CountDownLatch(1)
        var result: Location? = null
        if (Build.VERSION.SDK_INT >= 30) {
            val signal = CancellationSignal()
            try {
                lm.getCurrentLocation(chosen, signal, ctx.mainExecutor) { loc ->
                    result = loc
                    latch.countDown()
                }
                if (!latch.await(4, TimeUnit.SECONDS)) {
                    signal.cancel()
                }
            } catch (_: Throwable) {
                signal.cancel()
            }
        } else {
            val listener = object : LocationListener {
                override fun onLocationChanged(location: Location) {
                    result = location
                    latch.countDown()
                }
                @Deprecated("Deprecated in Java")
                override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
                override fun onProviderEnabled(provider: String) {}
                override fun onProviderDisabled(provider: String) {}
            }
            try {
                lm.requestSingleUpdate(chosen, listener, Looper.getMainLooper())
                latch.await(4, TimeUnit.SECONDS)
            } catch (_: Throwable) {
            } finally {
                try {
                    lm.removeUpdates(listener)
                } catch (_: Throwable) {
                }
            }
        }
        return result
    }

    fun geocodeSearch(ctx: Context, query: String): List<Map<String, Any?>> {
        val q = query.trim()
        if (q.isEmpty() || !Geocoder.isPresent()) return emptyList()
        val geocoder = Geocoder(ctx, Locale.SIMPLIFIED_CHINESE)
        val addresses: List<Address> = if (Build.VERSION.SDK_INT >= 33) {
            val latch = CountDownLatch(1)
            var out: List<Address> = emptyList()
            try {
                geocoder.getFromLocationName(q, 8) { list ->
                    out = list
                    latch.countDown()
                }
                latch.await(4, TimeUnit.SECONDS)
            } catch (_: Throwable) {
            }
            out
        } else {
            try {
                @Suppress("DEPRECATION")
                geocoder.getFromLocationName(q, 8) ?: emptyList()
            } catch (_: Throwable) {
                emptyList()
            }
        }
        return addresses.mapNotNull { addr ->
            if (!addr.hasLatitude() || !addr.hasLongitude()) return@mapNotNull null
            val formatted = formatAddress(addr) ?: q
            mapOf(
                "name" to (addr.featureName?.takeIf { it.isNotBlank() } ?: formatted),
                "detail" to formatted,
                "lat" to addr.latitude,
                "lng" to addr.longitude,
            )
        }
    }

    fun reverseGeocode(ctx: Context, lat: Double, lng: Double): String? {
        if (!lat.isFinite() || !lng.isFinite() || !Geocoder.isPresent()) return null
        val geocoder = Geocoder(ctx, Locale.SIMPLIFIED_CHINESE)
        val addresses: List<Address> = if (Build.VERSION.SDK_INT >= 33) {
            val latch = CountDownLatch(1)
            var out: List<Address> = emptyList()
            try {
                geocoder.getFromLocation(lat, lng, 1) { list ->
                    out = list
                    latch.countDown()
                }
                latch.await(4, TimeUnit.SECONDS)
            } catch (_: Throwable) {
            }
            out
        } else {
            try {
                @Suppress("DEPRECATION")
                geocoder.getFromLocation(lat, lng, 1) ?: emptyList()
            } catch (_: Throwable) {
                emptyList()
            }
        }
        return addresses.firstOrNull()?.let(::formatAddress)
    }

    private fun formatAddress(addr: Address): String? {
        val line = (0..addr.maxAddressLineIndex.coerceAtLeast(-1))
            .mapNotNull { addr.getAddressLine(it)?.trim()?.takeIf { s -> s.isNotEmpty() } }
            .firstOrNull()
        if (!line.isNullOrBlank()) return line
        val parts = listOfNotNull(
            addr.adminArea?.trim(),
            addr.locality?.trim(),
            addr.subLocality?.trim(),
            addr.thoroughfare?.trim(),
            addr.featureName?.trim(),
        ).filter { it.isNotEmpty() }.distinct()
        return if (parts.isEmpty()) null else parts.joinToString("")
    }
}
