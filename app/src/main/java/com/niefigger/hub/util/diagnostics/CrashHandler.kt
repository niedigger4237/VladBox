package com.niefigger.hub.util.diagnostics

import com.niefigger.hub.util.diagnostics.CrashRebirthPolicy
import android.annotation.SuppressLint
import android.content.Intent
import android.os.Build
import android.util.Log
import com.jakewharton.processphoenix.ProcessPhoenix
import com.niefigger.hub.BuildConfig
import com.niefigger.hub.NieFiggerHub
import com.niefigger.hub.util.logging.LogRedactor
import com.niefigger.hub.util.logging.Logs
import com.niefigger.hub.util.android.app
import com.niefigger.hub.ui.BlankActivity
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.text.SimpleDateFormat
import java.util.*
import java.util.regex.Pattern

object CrashHandler : Thread.UncaughtExceptionHandler {

    @Suppress("UNNECESSARY_SAFE_CALL")
    override fun uncaughtException(thread: Thread, throwable: Throwable) {
        // Resource exhaustion cannot be repaired by starting yet another
        // process, invoking Go logging, or allocating a large stack report.
        if (throwable is OutOfMemoryError) {
            try { Log.e("NieFiggerCrash", "OutOfMemoryError: " + throwable.message) }
            catch (_: Throwable) {}
            android.os.Process.killProcess(android.os.Process.myPid())
            return
        }
        // note: libc / go panic is in android log

        try {
            Log.e(thread.name, LogRedactor.text(throwable.stackTraceToString()))
        } catch (e: Exception) {
        }

        try {
            Logs.e(thread.toString())
            Logs.e(throwable.stackTraceToString())
        } catch (e: Exception) {
        }

        // Keep a crash report but do not repeatedly launch the same failing
        // Application/Activity initialization. The marker survives APK updates.
        val allowRebirth = runCatching {
            val marker = java.io.File(app.noBackupFilesDir,
                "crash-rebirth-" + android.os.Process.myUid() + "-" +
                    NieFiggerHub.application.process.hashCode())
            val now = System.currentTimeMillis()
            val previous = marker.takeIf { it.isFile }?.readText()?.trim()?.toLongOrNull()
            if (!CrashRebirthPolicy.allow(now, previous)) false
            else { marker.writeText(now.toString()); true }
        }.getOrDefault(false)
        if (allowRebirth) {
            try {
                ProcessPhoenix.triggerRebirth(app, Intent(app, BlankActivity::class.java).apply {
                    putExtra("sendLog", "NieFigger-Hub Crash")
                })
            } catch (_: Throwable) {
                android.os.Process.killProcess(android.os.Process.myPid())
            }
        } else {
            android.os.Process.killProcess(android.os.Process.myPid())
        }
    }

    fun formatThrowable(throwable: Throwable): String {
        var format = throwable.javaClass.name
        val message = throwable.message
        if (!message.isNullOrBlank()) {
            format += ": $message"
        }
        format += "\n"

        format += throwable.stackTrace.joinToString("\n") {
            "    at ${it.className}.${it.methodName}(${it.fileName}:${if (it.isNativeMethod) "native" else it.lineNumber})"
        }

        val cause = throwable.cause
        if (cause != null) {
            format += "\n\nCaused by: " + formatThrowable(cause)
        }

        return LogRedactor.text(format)
    }

    fun buildReportHeader(): String {
        var report = ""
        report += "NieFigger Hub ${NieFiggerHub.appVersionNameForDisplay} (${BuildConfig.VERSION_CODE})\n"
        report += "Date: ${getCurrentMilliSecondUTCTimeStamp()}\n\n"
        report += "OS_VERSION: ${getSystemPropertyWithAndroidAPI("os.version")}\n"
        report += "SDK_INT: ${Build.VERSION.SDK_INT}\n"
        report += if ("REL" == Build.VERSION.CODENAME) {
            "RELEASE: ${Build.VERSION.RELEASE}"
        } else {
            "CODENAME: ${Build.VERSION.CODENAME}"
        } + "\n"
        report += "ID: ${Build.ID}\n"
        report += "DISPLAY: ${Build.DISPLAY}\n"
        report += "INCREMENTAL: ${Build.VERSION.INCREMENTAL}\n"

        val systemProperties = getSystemProperties()

        report += "SECURITY_PATCH: ${systemProperties.getProperty("ro.build.version.security_patch")}\n"
        report += "IS_DEBUGGABLE: ${systemProperties.getProperty("ro.debuggable")}\n"
        report += "IS_EMULATOR: ${systemProperties.getProperty("ro.boot.qemu")}\n"
        report += "IS_TREBLE_ENABLED: ${systemProperties.getProperty("ro.treble.enabled")}\n"

        report += "TYPE: ${Build.TYPE}\n"
        report += "TAGS: ${Build.TAGS}\n\n"

        report += "MANUFACTURER: ${Build.MANUFACTURER}\n"
        report += "BRAND: ${Build.BRAND}\n"
        report += "MODEL: ${Build.MODEL}\n"
        report += "PRODUCT: ${Build.PRODUCT}\n"
        report += "BOARD: ${Build.BOARD}\n"
        report += "HARDWARE: ${Build.HARDWARE}\n"
        report += "DEVICE: ${Build.DEVICE}\n"
        report += "SUPPORTED_ABIS: ${
            Build.SUPPORTED_ABIS.filter { it.isNotBlank() }.joinToString(", ")
        }\n\n"


        // Preference values may contain credentials and subscription URLs.
        report += "Settings: omitted for privacy\n"

        report += "\n\n"

        return LogRedactor.text(report)
    }

    private fun getSystemProperties(): Properties {
        val systemProperties = Properties()

        // getprop commands returns values in the format `[key]: [value]`
        // Regex matches string starting with a literal `[`,
        // followed by one or more characters that do not match a closing square bracket as the key,
        // followed by a literal `]: [`,
        // followed by one or more characters as the value,
        // followed by string ending with literal `]`
        // multiline values will be ignored
        val propertiesPattern = Pattern.compile("^\\[([^]]+)]: \\[(.+)]$")
        try {
            val process = ProcessBuilder().command("/system/bin/getprop")
                .redirectErrorStream(true)
                .start()
            try {
                BufferedReader(InputStreamReader(process.inputStream)).use { reader ->
                    while (true) {
                        val line = reader.readLine() ?: break
                        val matcher = propertiesPattern.matcher(line)
                        if (!matcher.matches()) continue
                        val key = matcher.group(1) ?: continue
                        val value = matcher.group(2) ?: continue
                        if (key.isNotEmpty() && value.isNotEmpty()) {
                            systemProperties[key] = value
                        }
                    }
                }
            } finally {
                process.destroy()
            }
        } catch (e: IOException) {
            Logs.e(
                "Failed to get run \"/system/bin/getprop\" to get system properties.", e
            )
        }

        //for (String key : systemProperties.stringPropertyNames()) {
        //    Logger.logVerbose(key + ": " +  systemProperties.get(key));
        //}
        return systemProperties
    }

    private fun getSystemPropertyWithAndroidAPI(property: String): String? {
        return try {
            System.getProperty(property)
        } catch (e: Exception) {
            Logs.e("Failed to get system property \"" + property + "\":" + e.message)
            null
        }
    }

    @SuppressLint("SimpleDateFormat")
    private fun getCurrentMilliSecondUTCTimeStamp(): String {
        val df = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS z")
        df.timeZone = TimeZone.getTimeZone("UTC")
        return df.format(Date())
    }

}