// Self-update from this project's GitHub releases.
package com.skillshelf.app

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.widget.Toast
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

private const val MAX_APK_BYTES = 50 * 1024 * 1024
const val REPO = "Amrit-droid-og/SkillShelf"

class Release(val version: String, val apkUrl: String)

/** The newest release if it is newer than this build, else null. Blocking. */
fun latestRelease(current: String): Release? {
    val reply = realHttp.get("https://api.github.com/repos/$REPO/releases/latest", "application/vnd.github+json", 500_000)
    if (reply.code == 404) return null // no release yet
    if (reply.code != 200) throw FetchError("GitHub returned HTTP ${reply.code}")
    val json = JSONObject(String(reply.body))
    val version = json.getString("tag_name").removePrefix("v")
    if (!isNewer(version, current)) return null
    val assets = json.getJSONArray("assets")
    val apk = (0 until assets.length()).map { assets.getJSONObject(it).getString("browser_download_url") }
        .firstOrNull { it.endsWith(".apk") && it.startsWith("https://github.com/$REPO/") } ?: return null
    return Release(version, apk)
}

/** Downloads and installs. Android only accepts an APK signed with the same key as this one. Blocking. */
fun installRelease(context: Context, release: Release) {
    val file = File(context.cacheDir, "update.apk")
    val c = URL(release.apkUrl).openConnection() as HttpURLConnection
    c.connectTimeout = 15_000
    c.readTimeout = 30_000
    try {
        if (c.responseCode != 200) throw FetchError("Download failed (HTTP ${c.responseCode})")
        c.inputStream.use { input ->
            val bytes = readUpTo(input, MAX_APK_BYTES + 1)
            if (bytes.size > MAX_APK_BYTES) throw FetchError("Update is unexpectedly large")
            file.writeBytes(bytes)
        }
    } finally {
        c.disconnect()
    }
    val installer = context.packageManager.packageInstaller
    val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
    params.setAppPackageName(context.packageName)
    // After the first confirmed update, Android can apply later ones without asking.
    if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
    val id = installer.createSession(params)
    installer.openSession(id).use { session ->
        session.openWrite("app", 0, file.length()).use { out ->
            file.inputStream().use { it.copyTo(out) }
            session.fsync(out)
        }
        val status = PendingIntent.getBroadcast(
            context, id, Intent(context, InstallReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0,
        )
        session.commit(status.intentSender)
    }
    file.delete()
}

class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -1)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            PackageInstaller.STATUS_SUCCESS, PackageInstaller.STATUS_FAILURE_ABORTED -> Unit
            else -> Toast.makeText(
                context, "Update failed: ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}", Toast.LENGTH_LONG,
            ).show()
        }
    }
}
