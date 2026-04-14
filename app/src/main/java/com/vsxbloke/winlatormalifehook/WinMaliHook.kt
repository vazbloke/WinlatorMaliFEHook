package com.vsxbloke.winlatormalifehook

import android.app.Activity
import android.content.Intent
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam
import java.io.File
import android.os.Environment

class WinlatorDesktopLaunchHook : IXposedHookLoadPackage {

    override fun handleLoadPackage(lpparam: LoadPackageParam) {
        val isWinlator = lpparam.packageName == "com.antutu.ABenchMark"

        if (!isWinlator) return

        XposedBridge.log("Winlator Hook: Active for package ${lpparam.packageName}")

        // 1. The Launch Hook
        try {
            XposedHelpers.findAndHookMethod(
                "com.winlator.MainActivity",
                lpparam.classLoader,
                "onCreate",
                android.os.Bundle::class.java,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val activity = param.thisObject as Activity
                        val incomingIntent = activity.intent ?: return

                        if (incomingIntent.hasExtra("frontend_desktop_path")) {
                            val desktopFilePath = incomingIntent.getStringExtra("frontend_desktop_path")
                            XposedBridge.log("FE Hook: Frontend trigger! Reading .desktop file at: [$desktopFilePath]")

                            if (desktopFilePath != null) {
                                processDesktopFileAndLaunch(activity, desktopFilePath)
                            }

                            incomingIntent.removeExtra("frontend_desktop_path")
                            activity.intent = incomingIntent
                        }
                    }
                }
            )
        } catch (e: Throwable) {
            XposedBridge.log("Winlator Hook Error (MainActivity): ${e.message}")
        }

        // 2. The Auto-Quit Hook (Intercepting the private exit method)
        try {
            XposedHelpers.findAndHookMethod(
                "com.winlator.XServerDisplayActivity",
                lpparam.classLoader,
                "exit",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val activity = param.thisObject as Activity
                        val intent = activity.intent ?: return

                        if (intent.getBooleanExtra("frontend_auto_quit", false)) {
                            XposedBridge.log("FE Hook: Intercepted background exit() call. Initiating UI thread shutdown.")

                            // Instantly cancel Winlator's original exit method (prevents the restart loop)
                            param.result = null

                            // Push all UI and cleanup actions to the Main Thread
                            activity.runOnUiThread {
                                try {
//                                    android.widget.Toast.makeText(activity, "FE Hook: Returning to Frontend...", android.widget.Toast.LENGTH_SHORT).show()

                                    // Gracefully stop audio and X11 servers
                                    val winHandler = XposedHelpers.getObjectField(activity, "winHandler")
                                    XposedHelpers.callMethod(winHandler, "stop")

                                    val environment = XposedHelpers.getObjectField(activity, "environment")
                                    if (environment != null) {
                                        XposedHelpers.callMethod(environment, "stopEnvironmentComponents")
                                    }
                                } catch (e: Exception) {
                                    XposedBridge.log("WinlatorFE: Cleanup skipped - ${e.message}")
                                }

                                // Close the Activity stack properly so Android drops you back into Retrohrai
                                activity.finishAffinity()

                                // The delayed Nuclear Option
                                Thread {
                                    try {
                                        Thread.sleep(500)
                                        System.exit(0)
                                    } catch (e: Exception) {}
                                }.start()
                            }
                        }
                    }
                }
            )
        } catch (e: Throwable) {
            XposedBridge.log("Winlator Hook Error (XServerDisplayActivity exit): ${e.message}")
        }

        // 3. The Touch Controls Hider Hook
//        try {
//            XposedHelpers.findAndHookMethod(
//                "com.winlator.XServerDisplayActivity",
//                lpparam.classLoader,
//                "onCreate",
//                android.os.Bundle::class.java,
//                object : XC_MethodHook() {
//                    override fun afterHookedMethod(param: MethodHookParam) {
//                        try {
//                            val activity = param.thisObject
//                            val inputControlsView = XposedHelpers.getObjectField(activity, "inputControlsView")
//                            if (inputControlsView != null) {
//                                XposedHelpers.callMethod(inputControlsView, "setShowTouchscreenControls", false)
//                                XposedBridge.log("Successfully hid touch controls.")
//                            }
//                        } catch (e: Exception) {
//                            XposedBridge.log("Failed to hide touch controls: ${e.message}")
//                        }
//                    }
//                }
//            )
//        } catch (e: Throwable) {
//            XposedBridge.log("Winlator Hook Error (XServerDisplayActivity onCreate): ${e.message}")
//        }
    }

    private fun processDesktopFileAndLaunch(activity: Activity, filePath: String) {
        val desktopFile = File(filePath)

        if (!desktopFile.exists() || !desktopFile.canRead()) {
            android.widget.Toast.makeText(activity, "FE Hook Error: Cannot read .desktop file", android.widget.Toast.LENGTH_LONG).show()
            return
        }

        var containerId = 1 // Default fallback

        try {
            // Parse the .desktop file JUST to get the Container ID
            desktopFile.forEachLine { line ->
                val trimmed = line.trim()
                if (trimmed.startsWith("ContainerId=")) {
                    containerId = trimmed.substringAfter("ContainerId=").trim().toIntOrNull() ?: 1
                }
            }

//            android.widget.Toast.makeText(activity, "FE Hook: Launching Container $containerId", android.widget.Toast.LENGTH_SHORT).show()

            // Fire the internal Winlator Intent
            val runIntent = Intent()
            runIntent.setClassName(activity.packageName, "com.winlator.XServerDisplayActivity")

            runIntent.putExtra("container_id", containerId)
            runIntent.putExtra("shortcut_path", filePath)
            runIntent.putExtra("frontend_auto_quit", true)

            // Clear the original intent so it doesn't loop if you background the app
            activity.intent.removeExtra("frontend_desktop_path")

            activity.startActivity(runIntent)

        } catch (e: Exception) {
            android.widget.Toast.makeText(activity, "FE Hook CRASH: ${e.message}", android.widget.Toast.LENGTH_LONG).show()
        }
    }
}

class WinlatorShortcutExportHook : IXposedHookLoadPackage {
    override fun handleLoadPackage(lpparam: LoadPackageParam) {
        val isWinlator = lpparam.packageName == "com.antutu.ABenchMark"

        if (!isWinlator) return

        try {
            val containerManagerClass = XposedHelpers.findClass("com.winlator.container.ContainerManager", lpparam.classLoader)
            XposedBridge.hookAllMethods(containerManagerClass, "loadShortcuts", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val shortcuts = param.result as? ArrayList<*> ?: return
                    val exportDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "WinlatorMali/FrontendShortcuts")
                    if (!exportDir.exists()) exportDir.mkdirs()

                    for (shortcutObj in shortcuts) {
                        try {
                            val originalFile = XposedHelpers.getObjectField(shortcutObj, "file") as File
                            if (originalFile.isDirectory || !originalFile.name.endsWith(".desktop")) continue
                            val containerObj = XposedHelpers.getObjectField(shortcutObj, "container")
                            val containerId = XposedHelpers.getIntField(containerObj, "id")
                            exportShortcutForFrontend(originalFile, containerId, exportDir)
                        } catch (e: Exception) {}
                    }
                }
            })
        } catch (e: Exception) {
            XposedBridge.log("Shortcut Hook Error: ${e.message}")
        }
    }

    private fun exportShortcutForFrontend(originalFile: File, containerId: Int, exportDir: File) {
        val exportedFile = File(exportDir, originalFile.name)
        if (exportedFile.exists()) return
        try {
            val lines = originalFile.readLines().toMutableList()
            if (lines.none { it.startsWith("ContainerId=") }) lines.add("ContainerId=$containerId")
            exportedFile.writeText(lines.joinToString("\n"))
        } catch (e: Exception) {}
    }
}