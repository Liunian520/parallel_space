package com.parallelspace.parallel_space

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.core.content.ContextCompat

/** 快捷设置开关：开/关上次使用的模拟位置。 */
class MockTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        refresh()
    }

    private fun refresh() {
        val t = qsTile ?: return
        val globalRouteRunning =
            LocationRouteService.running && LocationRouteService.currentState()["mode"] == "global"
        val globalRoutePaused =
            globalRouteRunning && LocationRouteService.currentState()["paused"] == true
        val globalJoystickRunning =
            LocationJoystickService.running && LocationJoystickService.currentState()["mode"] == "global"
        val active = MockLocationService.isActive()
        t.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        t.label = "虚拟定位"
        if (Build.VERSION.SDK_INT >= 29) {
            t.subtitle = when {
                globalRouteRunning -> if (globalRoutePaused) "路线已暂停" else "路线回放中"
                globalJoystickRunning -> "摇杆控制中"
                active -> "运行中"
                else -> "已关闭"
            }
        }
        t.updateTile()
    }

    override fun onClick() {
        super.onClick()
        if (MockLocationService.isActive()) {
            if (LocationRouteService.running && LocationRouteService.currentState()["mode"] == "global") {
                try {
                    stopService(Intent(this, LocationRouteService::class.java))
                } catch (_: Throwable) {
                }
            }
            if (LocationJoystickService.running && LocationJoystickService.currentState()["mode"] == "global") {
                try {
                    stopService(Intent(this, LocationJoystickService::class.java))
                } catch (_: Throwable) {
                }
            }
            stopService(Intent(this, MockLocationService::class.java))
            MockLocationService.markStopping(this)
            refresh()
            return
        }
        val st = MockLocationService.lastState(this)
        val lat = st?.get("lat") as? Double
        val lng = st?.get("lng") as? Double
        if (lat == null || lng == null || !CloneLocationPolicy.isValidCoords(lat, lng)) {
            openApp()
            return
        }
        val alt = (st["altitude"] as? Number)?.toDouble() ?: 35.0
        val acc = (st["accuracy"] as? Number)?.toFloat() ?: 5f
        val jit = (st["jitterMeters"] as? Number)?.toFloat() ?: 0f
        try {
            MockLocationService.ensureProviders(this)
            MockLocationService.push(this, lat, lng, 0f, 0f, alt, acc, jit)
            MockLocationService.prepareStart(this, lat, lng, alt, acc, jit)
            ContextCompat.startForegroundService(
                this,
                Intent(this, MockLocationService::class.java)
                    .putExtra("lat", lat)
                    .putExtra("lng", lng)
                    .putExtra("altitude", alt)
                    .putExtra("accuracy", acc)
                    .putExtra("jitterMeters", jit),
            )
        } catch (e: SecurityException) {
            MockLocationService.clearPendingStart()
            openApp() // 未被选为模拟位置应用：打开 App 查看引导
        } catch (e: Exception) {
            MockLocationService.clearPendingStart()
            openApp() // 系统不允许从此处启动前台服务
        }
        refresh()
    }

    @SuppressLint("StartActivityAndCollapseDeprecated") // Intent 版本仅在 API < 34 使用
    private fun openApp() {
        val i = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 2, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(i)
        }
    }
}
