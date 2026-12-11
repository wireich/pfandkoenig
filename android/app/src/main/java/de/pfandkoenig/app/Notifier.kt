package de.pfandkoenig.app

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** Entscheidet, wann welche Meldung aufs Handy kommt. Die Daten liefert das Spiel (appInfo). */
object Notifier {
    const val CH_GAME = "spiel"
    const val CH_BG = "zaehler"

    @Volatile
    var foreground = false

    fun channels(c: Context) {
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_GAME, "Spiel-Meldungen", NotificationManager.IMPORTANCE_DEFAULT))
        nm.createNotificationChannel(
            NotificationChannel(CH_BG, "Schrittzähler im Hintergrund", NotificationManager.IMPORTANCE_MIN).apply { setShowBadge(false) }
        )
    }

    fun openApp(c: Context): PendingIntent = PendingIntent.getActivity(
        c, 0,
        Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    /** Gleicher Zufall wie im Spiel (hrand), damit Uwe hier und dort zur selben Zeit kommt. */
    fun hrand(seed: Int, i: Int): Double {
        var h = seed xor ((i + 1) * 0x9E3779B1L.toInt())
        h = (h xor (h ushr 16)) * 0x85EBCA6BL.toInt()
        h = (h xor (h ushr 13)) * 0xC2B2AE35L.toInt()
        return ((h xor (h ushr 16)).toLong() and 0xFFFFFFFFL) / 4294967296.0
    }

    private fun dayOf(ms: Long) = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDate().toString()
    private fun fmt(n: Long) = String.format(java.util.Locale.GERMANY, "%,d", n)

    @Synchronized
    fun check(c: Context) {
        val p = StepStore.prefs(c)
        val inf = try { JSONObject(p.getString("info", null) ?: return) } catch (e: Exception) { return }
        val ed = p.edit()
        val now = System.currentTimeMillis()
        val today = LocalDate.now().toString()
        val on = inf.optJSONObject("notif") ?: JSONObject()
        fun want(k: String) = on.optBoolean(k, true)
        val name = inf.optString("name", "").ifBlank { "Dein Penner" }

        // Schritte, die das Spiel noch nicht kennt (Vollrausch zählt nicht, nach Gabi nur halb)
        val koS = inf.optLong("koStart"); val koE = inf.optLong("koEnd"); val koKind = inf.optString("koKind")
        val arr = StepStore.pending(c)
        var eff = 0.0
        var todayRaw = 0L
        for (i in 0 until arr.length()) {
            val b = arr.getJSONObject(i)
            val n = b.optLong("n")
            val mid = (b.optLong("start") + b.optLong("end")) / 2
            eff += n * (if (mid in koS until koE) (if (koKind == "gabi") .5 else 0.0) else 1.0)
            if (dayOf(b.optLong("end")) == today) todayRaw += n
        }

        // Tüte voll
        val stamp = p.getLong("infoT", 0)
        val bagFree = inf.optInt("bagFree")
        val spb = maxOf(1, inf.optInt("stepsPerBottle", 100))
        if (bagFree > 0 && eff / spb >= bagFree && p.getLong("n_full", 0) != stamp) {
            ed.putLong("n_full", stamp)
            if (want("full")) show(c, 1, "Tüte voll!", "Die Tüte von $name ist voll. Ab zum Pfandautomaten!")
        }

        // Uwe
        val total = inf.optLong("total")
        val est = total + eff.toLong()
        val seed = inf.optDouble("seed", 0.0).toLong().toInt()
        val from = maxOf(p.getLong("n_uweK", 0), total / 1000)
        if (inf.optLong("uweUntil") < now) {
            var k = from + 1
            while (k <= est / 1000) {
                if (hrand(seed, k.toInt()) < .03) {
                    if (want("uwe")) show(c, 2, "Uwe ist da!", "Plötzlich läuft einer im Jogginganzug neben $name her: „Ich bin Uwe, und ich bin auch dabei.“")
                    break
                }
                k++
            }
        }
        ed.putLong("n_uweK", maxOf(from, est / 1000))

        // Zeit-Meldungen
        fun timed(key: String, w: String, end: Long, id: Int, title: String, text: String) {
            if (end in 1..now && p.getLong(key, 0) != end) {
                ed.putLong(key, end)
                if (want(w) && text.isNotBlank()) show(c, id, title, text)
            }
        }
        timed("n_train", "train", inf.optLong("trainEnd"), 3, "Weiterbildung fertig", inf.optString("trainText"))
        timed("n_ko", "ko", koE, 4, "Ausgeschlafen", inf.optString("koText"))
        timed("n_gabi", "gabi", inf.optLong("gabiReady"), 5, "Gabi ist wieder unvorsichtig",
            "Gabi hat ihre Handtasche wieder offen rumstehen. Traust du dich?")

        // Serie in Gefahr (abends)
        val hour = LocalTime.now().hour
        val sN = inf.optInt("streakN")
        if (hour in 20..21 && sN > 0 && inf.optString("streakLast") == LocalDate.now().minusDays(1).toString()
            && p.getString("n_streak", "") != today
        ) {
            val done = (if (inf.optString("streakDay") == today) inf.optLong("streakToday") else 0L) + todayRaw
            val goal = inf.optLong("streakGoal", 10000)
            if (done < goal) {
                ed.putString("n_streak", today)
                if (want("streak")) show(c, 6, "Serie in Gefahr",
                    "Noch ${fmt(goal - done)} Schritte, sonst ist deine Serie von $sN ${if (sN == 1) "Tag" else "Tagen"} weg!")
            }
        }

        // Neuer Auftrag (morgens, wenn die App heute noch nicht offen war)
        if (hour in 8..11 && p.getString("n_quest", "") != today) {
            ed.putString("n_quest", today)
            if (want("quest") && p.getString("opened", "") != today)
                show(c, 7, "Neuer Auftrag", "Achim hat einen neuen Auftrag für $name. Guck mal rein!")
        }
        ed.commit()
    }

    fun show(c: Context, id: Int, title: String, text: String) {
        if (foreground) return
        if (Build.VERSION.SDK_INT >= 33 &&
            c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        channels(c)
        val n = NotificationCompat.Builder(c, CH_GAME)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(openApp(c))
            .setAutoCancel(true)
            .build()
        try {
            c.getSystemService(NotificationManager::class.java).notify(id, n)
        } catch (e: Exception) {
        }
    }
}
