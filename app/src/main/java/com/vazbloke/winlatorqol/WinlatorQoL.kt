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
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader

class WinlatorQoLModule : IXposedHookLoadPackage {

    companion object {
        var activeContainerActivity: java.lang.ref.WeakReference<Activity>? = null
        var autoQuitArmed = false
        var isSyncing = false
    }

    override fun handleLoadPackage(lpparam: LoadPackageParam) {
        if (lpparam.packageName !in listOf("com.winlator", "com.antutu.ABenchMark")) return

        XposedBridge.log("WinlatorQoL: Hooking active for ${lpparam.packageName}")

        // 1. Shortcut sync Hook - gets called on launch of app (From either shortcut, or normal), and on resume of app (After exit from container)
        try {
            val mainActivityClass = XposedHelpers.findClass("com.winlator.MainActivity", lpparam.classLoader)
            XposedHelpers.findAndHookMethod(mainActivityClass, "onCreate", Bundle::class.java, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val activity = param.thisObject as Activity
                    val intent = activity.intent ?: return

                    // A. Handle Frontend Launch
                    intent.getStringExtra("frontend_desktop_path")?.let { path ->
                        XposedBridge.log("WinlatorQoL: Frontend trigger detected: $path")
                        processDesktopFileAndLaunch(activity, path)
                        intent.removeExtra("frontend_desktop_path")
                        activity.intent = intent
                    }

                    // B. Handle Return Sync (Since onCreate is called on exit)
                    XposedBridge.log("WinlatorQoL: MainActivity created/recreated. Syncing shortcuts...")
                    forceShortcutSync(activity)
                }
            })
        } catch (e: Exception) {
            XposedBridge.log("WinlatorQoL Error (MainActivity Hook): ${e.message}")
        }

        // 2. Auto-Quit Hook - Monitor to check when the executable has unalived
        try {
            val xServerActivityClass = XposedHelpers.findClass("com.winlator.XServerDisplayActivity", lpparam.classLoader)
            XposedHelpers.findAndHookMethod(xServerActivityClass, "onCreate", Bundle::class.java, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val activity = param.thisObject as Activity
                    if (activity.intent?.getBooleanExtra("frontend_auto_quit", false) == true) {
                        val targetExe = activity.intent.getStringExtra("frontend_target_exe") ?: "wineserver"
                        activeContainerActivity = java.lang.ref.WeakReference(activity)
                        autoQuitArmed = true
                        XposedBridge.log("WinlatorQoL: Auto-Quit Armed for $targetExe")
                        startNativeHeartbeatMonitor(targetExe)
                    }
                }
            })
        } catch (e: Exception) {
            XposedBridge.log("WinlatorQoL Error (XServerDisplayActivity Hook): ${e.message}")
        }

        // 3. UI Setting Injection - Show touch screen controls global setting
        try {
            val settingsFragmentClass = XposedHelpers.findClass("com.winlator.SettingsFragment", lpparam.classLoader)
            XposedHelpers.findAndHookMethod(settingsFragmentClass, "onCreateView", android.view.LayoutInflater::class.java, ViewGroup::class.java, Bundle::class.java, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    try {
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
                        if (innerLayout != null) {
                            innerLayout.addView(cb)
                            innerLayout.addView(desc)
                        } else {
                            mainLayout.addView(cb, 0)
                            mainLayout.addView(desc, 1)
                        }
                    } catch (e: Exception) {}
                }
            })
        } catch (e: Exception) {
            XposedBridge.log("WinlatorQoL Error (Settings Hook): ${e.message}")
        }

        // 4. Shortcut rewrite on Edit/Save
        try {
            val shortcutClass = XposedHelpers.findClass("com.winlator.container.Shortcut", lpparam.classLoader)
            XposedBridge.hookAllMethods(shortcutClass, "saveData", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    exportShortcut(param.thisObject)
                }
            })
        } catch (e: Exception) {
            XposedBridge.log("WinlatorQoL Error (Save Hook): ${e.message}")
        }
    }

    // HELPER METHODS
    private fun forceShortcutSync(activity: Activity) {
        if (isSyncing) return
        isSyncing = true

        Thread(Runnable {
            try {
                // 1. Create our OWN temporary ContainerManager.
                // This synchronously reads the filesystem instantly, bypassing all UI timing issues.
                val cmClass = XposedHelpers.findClass("com.winlator.container.ContainerManager", activity.classLoader)
                val cm = XposedHelpers.newInstance(cmClass, activity)

                // 2. Grab the list of containers it just parsed
                val containers = XposedHelpers.getObjectField(cm, "containers") as? java.util.ArrayList<*>

                if (containers == null || containers.isEmpty()) {
                    XposedBridge.log("WinlatorQoL: No containers found in the system to sync.")
                    return@Runnable
                }

                val exportDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Winlator/FrontendShortcuts")
                if (!exportDir.exists()) exportDir.mkdirs()

                var syncCount = 0

                // 3. Native File I/O: Loop through the containers and read their Desktop directories directly
                for (container in containers) {
                    try {
                        val containerId = XposedHelpers.getIntField(container, "id")

                        // Request the user directory, then manually append the Desktop folder
                        val userDir = XposedHelpers.callMethod(container, "getUserDir") as? File
                        if (userDir == null) continue

                        val desktopDir = File(userDir, "Desktop")

                        desktopDir.listFiles()?.forEach { file ->
                            if (file.isFile && file.name.endsWith(".desktop")) {

                                val exportedFile = File(exportDir, "${file.nameWithoutExtension}-$containerId.desktop")
                                val lines = file.readLines().toMutableList()

                                // Inject ContainerId for the frontend
                                val idIdx = lines.indexOfFirst { it.startsWith("ContainerId=") }
                                if (idIdx != -1) lines[idIdx] = "ContainerId=$containerId" else lines.add("ContainerId=$containerId")

                                exportedFile.writeText(lines.joinToString("\n"))
                                syncCount++
                            }
                        }
                    } catch (e: Exception) {
                        XposedBridge.log("WinlatorQoL: Error reading container desktop - ${e.message}")
                    }
                }

                XposedBridge.log("WinlatorQoL: Successfully synced $syncCount shortcuts.")

            } catch (t: Throwable) {
                XposedBridge.log("WinlatorQoL: Sync failed - ${t.message}")
            } finally {
                isSyncing = false
            }
        }).start()
    }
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
        if (!file.exists()) return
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
        Thread(Runnable {
            try {
                val searchTarget = if (targetExe.length > 15) targetExe.substring(0, 15) else targetExe
                var hasStarted = false

                // 1. Initial 15s window (1s poll)
                for (i in 0 until 15) {
                    if (!autoQuitArmed) return@Runnable // Stop monitor if unarmed
                    
                    val running = isProcessRunning(searchTarget)
                    if (running) {
                        hasStarted = true
                    } else if (hasStarted) {
                        // Was running, now stopped
                        XposedBridge.log("WinlatorQoL: $targetExe stopped during startup. Exiting UI.")
                        triggerUIExit()
                        return@Runnable
                    }
                    Thread.sleep(1000)
                }

                // 2. If it never started in 15s window
                if (!hasStarted) {
                    XposedBridge.log("WinlatorQoL: $targetExe never detected. Exiting UI.")
                    triggerUIExit()
                    return@Runnable
                }

                // 3. Main monitoring loop (3s poll)
                while (autoQuitArmed) {
                    Thread.sleep(3000)
                    if (!autoQuitArmed) return@Runnable
                    if (!isProcessRunning(searchTarget)) {
                        XposedBridge.log("WinlatorQoL: $targetExe is no longer running. Exiting UI.")
                triggerUIExit()
                        return@Runnable
                    }
                }
            } catch (e: Exception) {
                XposedBridge.log("WinlatorQoL: Heartbeat monitor error: ${e.message}")
            }
        }).start()
    }

    private fun isProcessRunning(target: String): Boolean {
        val proc = if (target.endsWith(".bat", true) || target.endsWith(".cmd", true)) "cmd.exe" else target
        return try {
            val p = Runtime.getRuntime().exec("ps")
            val r = BufferedReader(InputStreamReader(p.inputStream))
            var line: String?
            var running = false
            while (r.readLine().also { line = it } != null) {
                if (line!!.contains(proc, ignoreCase = true)) { running = true; break }
            }
            r.close(); p.destroy(); running
        } catch (e: Exception) { false }
    }

    private fun triggerUIExit() {
        val activity = activeContainerActivity?.get() ?: return
        if (!activity.isFinishing) {
            activity.runOnUiThread {
                try { XposedHelpers.callMethod(XposedHelpers.getObjectField(activity, "winHandler"), "stop") } catch (e: Exception) {}
                activity.finishAffinity()
                autoQuitArmed = false
            }
        }
    }
}