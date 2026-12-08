package com.zerosync.app.files

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Install an APK from Files with Android's own installer (PackageInstaller): no ContentProvider,
 * nothing shared. Android always shows its "Install?" screen; nothing installs without your tap.
 */
object ApkInstaller {
    /** Returns false when "Allow from this source" is off (Settings is opened for it instead). */
    suspend fun install(context: Context, apk: Uri): Boolean {
        val pm = context.packageManager
        if (!pm.canRequestPackageInstalls()) {
            Toast.makeText(context, "Turn on \"Allow from this source\", then tap the APK again", Toast.LENGTH_LONG).show()
            context.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            return false
        }
        val ok = withContext(Dispatchers.IO) {
            runCatching {
                val installer = pm.packageInstaller
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                val id = installer.createSession(params)
                installer.openSession(id).use { session ->
                    context.contentResolver.openInputStream(apk)!!.use { input ->
                        session.openWrite("app.apk", 0, -1).use { out ->
                            input.copyTo(out)
                            session.fsync(out)
                        }
                    }
                    // Result comes back to our own (not exported) receiver.
                    val pi = PendingIntent.getBroadcast(
                        context, id, Intent(context, InstallResultReceiver::class.java),
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                    )
                    session.commit(pi.intentSender)
                }
            }.isSuccess
        }
        if (!ok) Toast.makeText(context, "Can't read this APK", Toast.LENGTH_SHORT).show()
        return ok
    }
}

/** Shows Android's install confirm screen, then reports the result. */
class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            PackageInstaller.STATUS_SUCCESS -> Toast.makeText(context, "App installed", Toast.LENGTH_SHORT).show()
            PackageInstaller.STATUS_FAILURE_ABORTED -> {} // you tapped Cancel
            else -> Toast.makeText(
                context,
                intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "Install failed",
                Toast.LENGTH_LONG,
            ).show()
        }
    }
}
