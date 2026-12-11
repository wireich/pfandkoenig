package de.pfandkoenig.app

import android.Manifest
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat

/** Zählt Schritte, auch wenn die App zu ist (mit stiller Dauer-Meldung). */
class StepService : Service(), SensorEventListener {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Notifier.channels(this)
        val n = NotificationCompat.Builder(this, Notifier.CH_BG)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Pfandkönig zählt mit")
            .setContentText("Deine Schritte werden gezählt, auch wenn die App zu ist.")
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setContentIntent(Notifier.openApp(this))
            .build()
        try {
            if (Build.VERSION.SDK_INT >= 34) startForeground(7, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH)
            else startForeground(7, n)
        } catch (e: Exception) {
            stopSelf(); return
        }
        val sm = getSystemService(SensorManager::class.java)
        val s = sm.getDefaultSensor(Sensor.TYPE_STEP_COUNTER)
        if (s == null) { stopSelf(); return }
        // Sensor sammelt bis zu 1 Minute, das schont den Akku
        sm.registerListener(this, s, SensorManager.SENSOR_DELAY_NORMAL, 60_000_000)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onSensorChanged(e: SensorEvent) {
        StepStore.record(this, e.values[0])
        Notifier.check(this)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    override fun onDestroy() {
        try { getSystemService(SensorManager::class.java).unregisterListener(this) } catch (e: Exception) {}
        super.onDestroy()
    }

    companion object {
        fun allowed(c: Context) = Build.VERSION.SDK_INT < 29 ||
            c.checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED

        fun wanted(c: Context) = StepStore.prefs(c).getBoolean("bg", true)

        fun apply(c: Context) {
            val i = Intent(c, StepService::class.java)
            try {
                if (wanted(c) && allowed(c)) c.startForegroundService(i) else c.stopService(i)
            } catch (e: Exception) {
            }
        }
    }
}
