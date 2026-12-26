package cz.courierledger.portal

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

private const val WORK_NAME = "portal_ocr_reminder"
private const val CHANNEL_ID = "portal_ocr_reminders"
private const val NOTIFICATION_ID = 0x504F52

object PortalReminder {
    // Called after a successful import only when the user opted in.
    fun schedule(context: Context) {
        val request = OneTimeWorkRequestBuilder<PortalReminderWorker>()
            .setInitialDelay(PortalReminderTime.delayMillis(java.time.ZonedDateTime.now()), TimeUnit.MILLISECONDS)
            .build()
        WorkManager.getInstance(context)
            .enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.REPLACE, request)
        context.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
    }

    fun cancel(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
        context.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
    }
}

class PortalReminderWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        val context = applicationContext
        val manager = context.getSystemService(NotificationManager::class.java)
            ?: return Result.success()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) return Result.success()
        if (isStopped || !manager.areNotificationsEnabled()) return Result.success()

        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?: return Result.success()
        launch.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        launch.putExtra("open_portal_ocr", true)
        val openApp = PendingIntent.getActivity(
            context, NOTIFICATION_ID, launch,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID, "Напоминания об обновлении", NotificationManager.IMPORTANCE_DEFAULT
            )
        )
        if (manager.getNotificationChannel(CHANNEL_ID)?.importance == NotificationManager.IMPORTANCE_NONE) {
            return Result.success()
        }
        val notification = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle("KurierX")
            .setContentText("Проверьте, обновились ли данные в Kurýrní portál.")
            .setContentIntent(openApp)
            .setCategory(Notification.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .build()
        if (!isStopped) manager.notify(NOTIFICATION_ID, notification)
        return Result.success()
    }
}
