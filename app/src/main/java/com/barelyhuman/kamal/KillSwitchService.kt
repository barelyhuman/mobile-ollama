package com.barelyhuman.kamal

import android.app.Service
import android.content.Intent
import android.os.IBinder
import com.barelyhuman.kamal.data.KillSwitch

/**
 * Does nothing except notice that the app was swiped away from the recent apps list: Android tells no activity about
 * that, but it tells a service declared with stopWithTask="false". Then the kill switch ends the process.
 */
class KillSwitchService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    // Not sticky: once the process is gone it must not be started again by the system.
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int) = START_NOT_STICKY

    override fun onTaskRemoved(rootIntent: Intent?) {
        KillSwitch.engage("task removed")
    }
}
