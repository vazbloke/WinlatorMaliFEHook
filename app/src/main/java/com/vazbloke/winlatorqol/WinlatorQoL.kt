package com.vazbloke.winlatorqol

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Environment
import android.preference.PreferenceManager
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader

class WinlatorQoLModule : IXposedHookLoadPackage {

    companion object {
        var activeContainerActivity: java.lang.ref.WeakReference<Activity>? = null
        var autoQuitArmed = false
    }

    override fun handleLoadPackage(lpparam: LoadPackageParam) {
        if (lpparam.packageName !in listOf("com.winlator", "com.antutu.ABenchMark")) return

        // =========================================================
        // 1. Launch Hook
        // =========================================================
        XposedHelpers.findAndHookMethod("com.winlator.MainActivity", lpparam.classLoader, "onCreate", Bundle::class.java, object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val activity = param.thisObject as Activity
                val intent = activity.intent ?: return
                intent.getStringExtra("frontend_desktop_path")?.let { path ->
                    processDesktopFileAndLaunch(activity, path)
                    intent.removeExtra("frontend_desktop_path")
                    activity.intent = intent
                }
            }
        })

        // =========================================================
        // 2. Auto-Quit Arming
        // =========================================================
        XposedHelpers.findAndHookMethod("com.winlator.XServerDisplayActivity", lpparam.classLoader, "onCreate", Bundle::class.java, object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val activity = param.thisObject as Activity
                if (activity.intent?.getBooleanExtra("frontend_auto_quit", false) == true) {
                    activeContainerActivity = java.lang.ref.WeakReference(activity)
                    autoQuitArmed = true
                    startNativeHeartbeatMonitor(activity.intent.getStringExtra("frontend_target_exe") ?: "wineserver")
                }
            }
        })

        // =========================================================
        // 3. UI Settings Injection
        // =========================================================
        XposedHelpers.findAndHookMethod("com.winlator.SettingsFragment", lpparam.classLoader, "onCreateView", android.view.LayoutInflater::class.java, ViewGroup::class.java, Bundle::class.java, object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val view = param.result as? View ?: return
                val ctx = view.context
                val mainLayout = ((view as? ViewGroup)?.getChildAt(0) as? ScrollView)?.getChildAt(0) as? LinearLayout ?: return

                val prefs = PreferenceManager.getDefaultSharedPreferences(ctx)
                val cb = CheckBox(ctx).apply {
                    text = "Show touch screen controls by default"
                    isChecked = prefs.getBoolean("show_touch_controls", true)
                    setOnCheckedChangeListener { _, isC -> prefs.edit().putBoolean("show_touch_controls", isC).apply() }
                    layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = 16 }
                }
                val desc = TextView(ctx).apply {
                    text = "If unchecked, controls function normally, just visually hidden"
                    textSize = 12f
                    alpha = 0.6f
                    layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(32, 0, 0, 16) }
                }

                val innerLayout = (mainLayout.getChildAt(0) as? ViewGroup)?.getChildAt(0) as? LinearLayout
                if (innerLayout != null) { innerLayout.addView(cb); innerLayout.addView(desc) }
                else { mainLayout.addView(cb, 0); mainLayout.addView(desc, 1) }
            }
        })

        // =========================================================
        // 4. Shortcut Sync (Bulk & Live)
        // =========================================================
        XposedHelpers.findAndHookMethod("com.winlator.container.ContainerManager", lpparam.classLoader, "loadShortcuts", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                (param.result as? ArrayList<*>)?.forEach { exportShortcut(it) }
            }
        })

        XposedHelpers.findAndHookMethod("com.winlator.container.Shortcut", lpparam.classLoader, "saveData", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                exportShortcut(param.thisObject)
            }
        })
    }

    // =========================================================
    // HELPER METHODS
    // =========================================================

    private fun exportShortcut(shortcutObj: Any) {
        try {
            val originalFile = XposedHelpers.getObjectField(shortcutObj, "file") as File
            if (originalFile.isDirectory || !originalFile.name.endsWith(".desktop")) return
            val containerId = XposedHelpers.getIntField(XposedHelpers.getObjectField(shortcutObj, "container"), "id")

            val exportDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Winlator/FrontendShortcuts")
            if (!exportDir.exists()) exportDir.mkdirs()

            val exportedFile = File(exportDir, "${originalFile.nameWithoutExtension}-$containerId.desktop")
            val lines = originalFile.readLines().toMutableList()

            val idIdx = lines.indexOfFirst { it.startsWith("ContainerId=") }
            if (idIdx != -1) lines[idIdx] = "ContainerId=$containerId" else lines.add("ContainerId=$containerId")

            exportedFile.writeText(lines.joinToString("\n"))
        } catch (e: Exception) {}
    }

    private fun processDesktopFileAndLaunch(activity: Activity, filePath: String) {
        val file = File(filePath)
        if (!file.exists()) { Toast.makeText(activity, "FE Hook Error: Cannot read file", Toast.LENGTH_LONG).show(); return }

        var containerId = 1
        var targetExe = "wineserver"

        file.forEachLine { line ->
            val trimmed = line.trim()
            if (trimmed.startsWith("ContainerId=")) containerId = trimmed.substringAfter("=").toIntOrNull() ?: 1
            else if (trimmed.startsWith("Exec=")) {
                Regex("([^\\\\/]+\\.(?:exe|bat|lnk|cmd))", RegexOption.IGNORE_CASE).find(trimmed)?.let { targetExe = it.value }
            }
        }

        val runIntent = Intent().setClassName(activity.packageName, "com.winlator.XServerDisplayActivity")
        runIntent.putExtra("container_id", containerId)
        runIntent.putExtra("shortcut_path", filePath)
        runIntent.putExtra("frontend_auto_quit", true)
        runIntent.putExtra("frontend_target_exe", targetExe)

        activity.startActivity(runIntent)
    }

    private fun startNativeHeartbeatMonitor(targetExe: String) {
        Thread {
            try {
                Thread.sleep(8000) // 8-second delay allows wineboot and initial temp cmd.exe scripts to die naturally
                var found = false

                for (i in 0..15) {
                    if (!autoQuitArmed) return@Thread
                    if (isProcessRunning(targetExe)) { found = true; break }
                    Thread.sleep(1000)
                }

                if (!found) { triggerUIExit(); return@Thread }

                while (autoQuitArmed && isProcessRunning(targetExe)) {
                    Thread.sleep(3000)
                }

                triggerUIExit()
            } catch (e: Exception) {}
        }.start()
    }

    private fun isProcessRunning(targetExe: String): Boolean {
        // Map .bat and .cmd execution natively to cmd.exe
        val procName = if (targetExe.endsWith(".bat", true) || targetExe.endsWith(".cmd", true)) "cmd.exe" else targetExe

        // Android's standard 'ps' command truncates process names to 15 characters. This slices the target to match.
        val searchTarget = if (procName.length > 15) procName.substring(0, 15) else procName

        try {
            val p = Runtime.getRuntime().exec("ps")
            val r = BufferedReader(InputStreamReader(p.inputStream))
            var line: String?
            while (r.readLine().also { line = it } != null) {
                if (line!!.contains(searchTarget, ignoreCase = true)) return true
            }
            r.close(); p.destroy()
        } catch (e: Exception) {}
        return false
    }

    private fun triggerUIExit() {
        val activity = activeContainerActivity?.get() ?: return
        if (!activity.isFinishing) {
            activity.runOnUiThread {
                try { XposedHelpers.callMethod(XposedHelpers.getObjectField(activity, "winHandler"), "stop") } catch (e: Exception) {}
                activity.finishAndRemoveTask()
                autoQuitArmed = false
            }
        }
    }
}