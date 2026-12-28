package dev.aienv

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import java.net.HttpURLConnection
import java.net.URL

object Notify {
    const val APPROVAL = "approvals"
    const val TASK = "tasks"
    const val NEWS = "news"
    private const val RUNNING = "running"

    /** True while the app is on screen. */
    @Volatile var visible = false
    @Volatile private var serviceRunning = false
    @Volatile private var waiting = false

    private fun manager(context: Context) = context.getSystemService(NotificationManager::class.java)

    fun channels(context: Context) {
        listOf(
            NotificationChannel(APPROVAL, "Permission requests", NotificationManager.IMPORTANCE_HIGH),
            NotificationChannel(TASK, "Finished tasks", NotificationManager.IMPORTANCE_DEFAULT),
            NotificationChannel(NEWS, "News and updates", NotificationManager.IMPORTANCE_DEFAULT),
            NotificationChannel(RUNNING, "Agent running", NotificationManager.IMPORTANCE_LOW),
        ).forEach { manager(context).createNotificationChannel(it) }
    }

    fun allowed(context: Context) = Build.VERSION.SDK_INT < 33 ||
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun build(context: Context, channel: String, title: String, text: String, url: String = ""): Notification {
        val open = if (url.isEmpty()) Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            else Intent(Intent.ACTION_VIEW, Uri.parse(url))
        val tap = PendingIntent.getActivity(context, (channel + url).hashCode(), open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_terminal)
            .setContentTitle(title).setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(tap).setAutoCancel(true)
            .build()
    }

    /** Task and approval alerts are skipped while the person is already looking at the app. */
    fun show(context: Context, channel: String, id: Int, title: String, text: String, url: String = "") {
        if ((visible && channel != NEWS) || !allowed(context)) return
        runCatching {
            channels(context)
            manager(context).notify(channel, id, build(context, channel, title, text, url))
        }
    }

    /** Removes alerts the open app already shows. */
    fun clearSeen(context: Context) {
        runCatching {
            manager(context).activeNotifications.filter { it.tag == APPROVAL || it.tag == TASK }
                .forEach { manager(context).cancel(it.tag, it.id) }
        }
    }

    fun running(context: Context): Notification {
        channels(context)
        return if (waiting) build(context, RUNNING, "Permission needed", "Open PalmForge to allow or deny.")
        else build(context, RUNNING, "Agent is working", "PalmForge will tell you when it needs you.")
    }

    /** Keeps the foreground notice accurate when an approval is waiting. */
    fun setWaiting(context: Context, value: Boolean) {
        if (waiting == value) return
        waiting = value
        if (serviceRunning) runCatching { manager(context).notify(1, running(context)) }
    }

    fun serviceStarted() {
        serviceRunning = true
    }

    fun serviceStopped() {
        serviceRunning = false
        waiting = false
    }
}

/** Keeps the app process alive while a task runs, so it can notice approvals and results. */
class AgentService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        runCatching {
            if (Build.VERSION.SDK_INT >= 29) startForeground(1, Notify.running(this), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            else startForeground(1, Notify.running(this))
            Notify.serviceStarted()
        }.onFailure { stopSelf() }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        Notify.serviceStopped()
        super.onDestroy()
    }

    // Swiping the app away ends its tasks' watchers, so the notice must go too.
    override fun onTaskRemoved(rootIntent: Intent?) = stopSelf()

    // Android 15 limits how long this kind of service may run.
    override fun onTimeout(startId: Int, fgsType: Int) = stopSelf()

    companion object {
        fun start(context: Context) {
            runCatching { context.startForegroundService(Intent(context, AgentService::class.java)) }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, AgentService::class.java)) }
        }
    }
}

private const val NEWS_URL = "https://raw.githubusercontent.com/$UPDATE_REPO/main/announcements.json"
private const val NEWS_JOB = 41

/** Every few hours, and whenever the app opens, looks for developer messages and a new release. */
class NewsJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        kotlin.concurrent.thread {
            check(applicationContext)
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters) = false

    companion object {
        @Synchronized
        fun check(context: Context) {
            val app = context.applicationContext
            runCatching { announcements(app) }
            runCatching { update(app) }
        }

        fun checkAsync(context: Context) {
            val app = context.applicationContext
            kotlin.concurrent.thread { check(app) }
        }

        private fun announcements(context: Context) {
            val prefs = context.getSharedPreferences("news", Context.MODE_PRIVATE)
            val c = URL(NEWS_URL).openConnection() as HttpURLConnection
            c.connectTimeout = 10_000
            c.readTimeout = 10_000
            if (c.responseCode != 200 || !Notify.allowed(context)) return
            val text = c.inputStream.bufferedReader().use { it.readText() }
            parseAnnouncements(text, prefs.getLong("last", 0)).forEach {
                Notify.show(context, Notify.NEWS, it.id.toInt(), it.title, it.body, it.url)
                prefs.edit().putLong("last", it.id).apply()
            }
        }

        private fun update(context: Context) {
            if (!Settings(context).updateCheck || !Notify.allowed(context)) return
            val found = Updater.latest(context) ?: return
            val prefs = context.getSharedPreferences("news", Context.MODE_PRIVATE)
            if (prefs.getString("version", "") == found.version) return
            Notify.show(context, Notify.NEWS, -1, "PalmForge ${found.version} is available", "Open the app to update.")
            prefs.edit().putString("version", found.version).apply()
        }

        fun schedule(context: Context) {
            val jobs = context.getSystemService(JobScheduler::class.java)
            if (jobs.getPendingJob(NEWS_JOB) != null) return
            jobs.schedule(JobInfo.Builder(NEWS_JOB, ComponentName(context, NewsJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(3 * 60 * 60 * 1000L)
                .setPersisted(true)
                .build())
        }
    }
}
