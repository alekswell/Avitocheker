package com.avitocheker

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlin.random.Random

class WatchService : Service() {

    companion object {
        private const val ONGOING_ID = 1
        private const val MIN_INTERVAL = 120   // не чаще раза в 2 минуты
        private const val MAX_INTERVAL = 3600  // не реже раза в час

        fun start(ctx: Context) {
            val i = Intent(ctx, WatchService::class.java)
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }

        const val ACTION_NOW = "com.avitocheker.CHECK_NOW"

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, WatchService::class.java))
        }

        fun checkNow(ctx: Context) {
            val i = Intent(ctx, WatchService::class.java).setAction(ACTION_NOW)
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }
    }

    @Volatile
    private var worker: Thread? = null

    private val sem = Semaphore(0)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createChannels()
        val n = ongoing("Слежение запущено")
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(ONGOING_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(ONGOING_ID, n)
        }
        Store.setRunning(this, true)
        if (intent?.action == ACTION_NOW) {
            Store.setBlockStreak(this, 0)
            sem.release()
        }
        val w = worker
        if (w == null || !w.isAlive) {
            val t = Thread { loop() }
            worker = t
            t.start()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        Store.setRunning(this, false)
        Store.setStatus(this, "Слежение остановлено")
        worker?.interrupt()
        super.onDestroy()
    }

    // ---------- основной цикл ----------

    private fun loop() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        try {
            while (!Thread.currentThread().isInterrupted) {
                var blocked = false
                var failed = false
                var reason = ""
                var active = 0
                val wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "avitocheker:check")
                wl.acquire(5 * 60 * 1000L)
                try {
                    val list = Store.searches(this).filter { it.enabled }
                    active = list.size
                    for ((i, s) in list.withIndex()) {
                        if (i > 0) Thread.sleep(3000L + Random.nextLong(5000L))
                        when (val r = Avito.fetch(applicationContext, s)) {
                            is Avito.Result.Ok -> handle(s, r.ads)
                            is Avito.Result.Blocked -> { blocked = true; reason = r.reason }
                            is Avito.Result.Error -> { failed = true; reason = r.message }
                        }
                        if (blocked) break
                    }
                } catch (e: InterruptedException) {
                    throw e
                } catch (e: Exception) {
                    failed = true
                } finally {
                    if (wl.isHeld) wl.release()
                }

                // автоподстройка частоты
                var iv = Store.interval(this)
                var streak = Store.blockStreak(this)
                if (active == 0) {
                    // нечего проверять — интервал не трогаем
                } else if (blocked) {
                    streak += 1
                    iv = minOf(MAX_INTERVAL, iv * 2)
                } else if (failed) {
                    iv = minOf(MAX_INTERVAL, (iv * 1.5).toInt())
                } else {
                    streak = 0
                    iv = maxOf(MIN_INTERVAL, (iv * 0.9).toInt())
                }
                Store.setInterval(this, iv)
                Store.setBlockStreak(this, streak)

                var delaySec = iv.toLong()
                if (isNight()) delaySec *= 2
                if (blocked && streak >= 3) delaySec = maxOf(delaySec, 1800L)
                delaySec = (delaySec * (0.85 + Random.nextDouble() * 0.3)).toLong()

                val time = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
                val mins = maxOf(1L, delaySec / 60)
                val status = when {
                    active == 0 -> "Нет включённых поисков"
                    blocked -> "Авито ограничил доступ ($reason). Следующая попытка через $mins мин"
                    failed -> "Ошибка в $time ($reason). Следующая попытка через $mins мин"
                    else -> "Проверено в $time. Следующая проверка через $mins мин"
                }
                Store.setStatus(this, status)
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.notify(ONGOING_ID, ongoing(status))

                sem.tryAcquire(delaySec, TimeUnit.SECONDS)
            }
        } catch (e: InterruptedException) {
            // служба остановлена
        }
    }

    private fun isNight(): Boolean {
        val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        return h in 0..6
    }

    private fun handle(s: Search, ads: List<Avito.Ad>) {
        val firstRun = !Store.hasSeen(this, s.id)
        val seen = Store.seen(this, s.id)
        var notified = 0
        for (ad in ads) {
            if (ad.id in seen) continue
            seen.add(ad.id)
            val priceOk = ad.price >= s.pmin && (s.pmax <= 0 || ad.price <= s.pmax)
            if (!priceOk) continue
            Store.addFound(this, Found(ad.id, ad.title, ad.price, ad.url, s.query, System.currentTimeMillis()))
            if (!firstRun && notified < 10) {
                notifyAd(s, ad)
                notified++
            }
        }
        Store.saveSeen(this, s.id, seen)
    }

    // ---------- уведомления ----------

    private fun createChannels() {
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(
                NotificationChannel("service", "Работа в фоне", NotificationManager.IMPORTANCE_LOW)
            )
            nm.createNotificationChannel(
                NotificationChannel("ads", "Найденные объявления", NotificationManager.IMPORTANCE_HIGH)
            )
        }
    }

    private fun builder(channel: String): Notification.Builder =
        if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, channel) else Notification.Builder(this)

    private fun ongoing(text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return builder("service")
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle("Avitocheker")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }

    private fun notifyAd(s: Search, ad: Avito.Ad) {
        val view = Intent(Intent.ACTION_VIEW, Uri.parse(ad.url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val pi = PendingIntent.getActivity(
            this, ad.id.hashCode(), view,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n = builder("ads")
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(ad.title)
            .setContentText("${Fmt.price(ad.price)} · ${s.query}")
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(ad.id.hashCode(), n)
    }
}
