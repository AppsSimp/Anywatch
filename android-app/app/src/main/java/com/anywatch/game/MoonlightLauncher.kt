package com.anywatch.game

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.util.Log

class MoonlightLauncher(private val context: Context) {

    fun findInstalledMoonlightPackage(): String? {
        val pm = context.packageManager
        for (pkg in MOONLIGHT_PACKAGES) {
            val installed = runCatching {
                pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0))
                true
            }.recoverCatching {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(pkg, 0)
                true
            }.getOrDefault(false)
            if (installed) return pkg
        }
        return null
    }

    fun launchStream(hostIp: String, appName: String): Boolean {
        val moonlightPkg = findInstalledMoonlightPackage()
        if (moonlightPkg == null) {
            Log.w(TAG, "Moonlight (com.limelight / com.limelight.noir) is not installed")
            return false
        }

        // Try direct Shortcut / AppView activity intent with host & app extras first
        val shortcutIntent = Intent(Intent.ACTION_VIEW).apply {
            setPackage(moonlightPkg)
            data = Uri.Builder()
                .scheme("moonlight")
                .authority("stream")
                .appendQueryParameter("host", hostIp)
                .appendQueryParameter("app", appName)
                .build()
            putExtra("Host", hostIp)
            putExtra("AppName", appName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        val resolved = runCatching {
            if (shortcutIntent.resolveActivity(context.packageManager) != null) {
                context.startActivity(shortcutIntent)
                true
            } else {
                false
            }
        }.getOrDefault(false)

        if (resolved) {
            Log.i(TAG, "Launched Moonlight ($moonlightPkg) via stream URI for $hostIp / $appName")
            return true
        }

        // Fallback: launch Moonlight main/leanback launcher activity with extras
        val launchIntent = context.packageManager.getLaunchIntentForPackage(moonlightPkg)
            ?: context.packageManager.getLeanbackLaunchIntentForPackage(moonlightPkg)
            ?: Intent().apply {
                component = ComponentName(moonlightPkg, "$moonlightPkg.PcView")
            }

        return runCatching {
            launchIntent.apply {
                putExtra("Host", hostIp)
                putExtra("AppName", appName)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(launchIntent)
            Log.i(TAG, "Launched Moonlight ($moonlightPkg) via launcher intent")
            true
        }.getOrElse {
            Log.e(TAG, "Failed to launch Moonlight: ${it.message}", it)
            false
        }
    }

    companion object {
        private const val TAG = "MoonlightLauncher"
        private val MOONLIGHT_PACKAGES = listOf("com.limelight", "com.limelight.noir")
    }
}
