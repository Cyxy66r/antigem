package ai.antigem.data.automation

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.io.File

/**
 * Runs executable user scripts stored under files/home/.config/janvios/routines/<trigger>/
 * on boot, charger connection, or low battery.
 */
class JanviRoutineReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val trigger = when (intent?.action) {
            Intent.ACTION_BOOT_COMPLETED -> "boot"
            Intent.ACTION_POWER_CONNECTED -> "charging"
            Intent.ACTION_BATTERY_LOW -> "battery_low"
            else -> return
        }
        val pending = goAsync()
        Thread {
            try {
                val dir = File(context.filesDir, "home/.config/janvios/routines/$trigger")
                if (!dir.isDirectory) return@Thread
                val bash = File(context.filesDir, "usr/bin/bash")
                val scripts = dir.listFiles()?.filter { it.isFile && it.canExecute() }?.sortedBy { it.name }.orEmpty()
                for (script in scripts) {
                    try {
                        val cmd = if (bash.canExecute()) {
                            arrayOf(bash.absolutePath, script.absolutePath)
                        } else {
                            arrayOf("/system/bin/sh", script.absolutePath)
                        }
                        ProcessBuilder(*cmd)
                            .directory(File(context.filesDir, "home"))
                            .redirectErrorStream(true)
                            .start()
                    } catch (_: Exception) {
                        // Continue remaining routine scripts
                    }
                }
            } finally {
                pending.finish()
            }
        }.start()
    }
}
