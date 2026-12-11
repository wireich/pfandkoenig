package de.pfandkoenig.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Nach einem Neustart des Handys (oder App-Update) den Zähler wieder anwerfen. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        StepService.apply(c)
        StepWorker.schedule(c)
    }
}
