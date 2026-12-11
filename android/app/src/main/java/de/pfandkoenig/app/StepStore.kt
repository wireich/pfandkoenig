package de.pfandkoenig.app

import android.content.Context
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject

/**
 * Merkt sich die Schritte, die das Spiel noch nicht bekommen hat.
 * Der Schrittsensor zählt seit dem letzten Neustart des Handys hoch;
 * hier wird daraus "so viele Schritte zwischen Zeit A und Zeit B".
 */
object StepStore {
    fun prefs(c: Context) = c.getSharedPreferences("pfand", Context.MODE_PRIVATE)

    @Synchronized
    fun record(c: Context, counter: Float): Int {
        val p = prefs(c)
        val now = System.currentTimeMillis()
        val v = counter.toLong()
        val boot = now - SystemClock.elapsedRealtime()
        val last = p.getLong("last", -1L)
        val lastT = p.getLong("lastT", now)
        val lastBoot = p.getLong("boot", boot)
        val rebooted = Math.abs(boot - lastBoot) > 120_000L || v < last
        val n = when {
            last < 0 -> 0L          // allererster Wert: ab jetzt zählen
            rebooted -> v           // Handy neu gestartet: Sensor fing bei 0 an
            else -> v - last
        }
        val ed = p.edit().putLong("last", v).putLong("lastT", now).putLong("boot", boot)
        if (n in 1..200_000) {
            val start = minOf(if (rebooted) maxOf(lastT, boot) else lastT, now - 1)
            val arr = JSONArray(p.getString("pend", "[]"))
            arr.put(JSONObject().put("start", start).put("end", now).put("n", n))
            ed.putString("pend", arr.toString())
        }
        ed.commit()
        return n.toInt()
    }

    @Synchronized
    fun pending(c: Context): JSONArray = try {
        JSONArray(prefs(c).getString("pend", "[]"))
    } catch (e: Exception) {
        JSONArray()
    }

    /** Die ersten k Einträge hat das Spiel übernommen. */
    @Synchronized
    fun drop(c: Context, k: Int) {
        val arr = pending(c)
        val out = JSONArray()
        for (i in k until arr.length()) out.put(arr.get(i))
        prefs(c).edit().putString("pend", out.toString()).commit()
    }
}
