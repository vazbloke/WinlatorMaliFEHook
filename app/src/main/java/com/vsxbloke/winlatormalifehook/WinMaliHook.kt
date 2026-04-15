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

//#TODO
// Have it rewrite the shortcuts every time. Cos if the control profiles change it won't reflect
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

        // 3. The Touch Controls Hider Hook & Settings Injection
        try {
            // Inject into Settings UI
            XposedHelpers.findAndHookMethod(
                "com.winlator.SettingsFragment",
                lpparam.classLoader,
                "onCreateView",
                android.view.LayoutInflater::class.java,
                android.view.ViewGroup::class.java,
                android.os.Bundle::class.java,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val view = param.result as? android.view.View ?: return
                        val context = view.context

                        // Find the main LinearLayout inside the ScrollView
                        // In settings_fragment.xml, it's the only child of the ScrollView
                        val scrollView = (view as? android.view.ViewGroup)?.getChildAt(0) as? android.widget.ScrollView
                        val mainLayout = scrollView?.getChildAt(0) as? android.widget.LinearLayout ?: return

                        val prefs = android.preference.PreferenceManager.getDefaultSharedPreferences(context)

                        val checkBox = android.widget.CheckBox(context).apply {
                            text = "Show touch screen controls by default"
                            isChecked = prefs.getBoolean("show_touch_controls", true)
                            setOnCheckedChangeListener { _, isChecked ->
                                prefs.edit().putBoolean("show_touch_controls", isChecked).apply()
                            }
                            val params = android.widget.LinearLayout.LayoutParams(
                                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
                            )
                            params.setMargins(0, 16, 0, 0)
                            layoutParams = params
                        }

                        val description = android.widget.TextView(context).apply {
                            text = "If unchecked, the controls will function normally, just visually hidden"
                            textSize = 12f
                            alpha = 0.6f
                            val params = android.widget.LinearLayout.LayoutParams(
                                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
                            )
                            params.setMargins(32, 0, 0, 16)
                            layoutParams = params
                        }

                        // Add it to the end of the first section (Mouse) or just at the top of the main layout
                        // Let's add it to the first FieldSet we find
                        val firstFieldSet = mainLayout.getChildAt(0) as? android.view.ViewGroup
                        val innerLayout = firstFieldSet?.getChildAt(0) as? android.widget.LinearLayout
                        if (innerLayout != null) {
                            innerLayout.addView(checkBox)
                            innerLayout.addView(description)
                        } else {
                            mainLayout.addView(checkBox, 0)
                            mainLayout.addView(description, 1)
                        }
                    }
                }
            )

            // Honor the setting in XServerDisplayActivity
            XposedHelpers.findAndHookMethod(
                "com.winlator.XServerDisplayActivity",
                lpparam.classLoader,
                "onCreate",
                android.os.Bundle::class.java,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        try {
                            val activity = param.thisObject as Activity
                            val prefs = android.preference.PreferenceManager.getDefaultSharedPreferences(activity)
                            val shouldShow = prefs.getBoolean("show_touch_controls", true)

                            val inputControlsView = XposedHelpers.getObjectField(activity, "inputControlsView")
                            if (inputControlsView != null) {
                                XposedHelpers.callMethod(inputControlsView, "setShowTouchscreenControls", shouldShow)
                                XposedBridge.log("FE Hook: Touch controls visibility set to ${shouldShow}")
                            }
                        } catch (e: Exception) {
                            XposedBridge.log("Failed to handle touch controls: ${e.message}")
                        }
                    }
                }
            )
        } catch (e: Throwable) {
            XposedBridge.log("Winlator Hook Error (Settings/Touch): ${e.message}")
        }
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
        val exportedFileName = "${originalFile.nameWithoutExtension}-$containerId.desktop"
        val exportedFile = File(exportDir, exportedFileName)
        if (exportedFile.exists()) return
        try {
            val lines = originalFile.readLines().toMutableList()
            if (lines.none { it.startsWith("ContainerId=") }) lines.add("ContainerId=$containerId")
            exportedFile.writeText(lines.joinToString("\n"))
        } catch (e: Exception) {}
    }
}