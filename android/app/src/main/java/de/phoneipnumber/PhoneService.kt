package de.phoneipnumber

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** Keeps the signaling connection alive so calls ring while the app is closed. */
class PhoneService : Service() {
    private val scope = MainScope()
    private val nm get() = getSystemService(NotificationManager::class.java)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        nm.createNotificationChannel(NotificationChannel(CH_STATUS, "Verbindung", NotificationManager.IMPORTANCE_MIN))
        nm.createNotificationChannel(NotificationChannel(CH_CALL, "Eingehende Anrufe", NotificationManager.IMPORTANCE_HIGH).apply {
            setSound(null, null) // ringtone is played by Phone
        })
        foreground(withMic = false)
        Phone.start(this)
        scope.launch {
            combine(Phone.conn, Phone.call, Phone.me) { c, call, me -> Triple(c, call, me) }.collect { (c, call, me) ->
                nm.notify(ID_STATUS, status(c, call, me?.first))
                if (call.phase == Phase.Incoming) nm.notify(ID_CALL, incoming(call)) else nm.cancel(ID_CALL)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_DECLINE -> Phone.decline()
            ACTION_HANGUP -> Phone.hangup()
            ACTION_MIC -> foreground(withMic = true)
            ACTION_IDLE -> foreground(withMic = false)
            ACTION_STOP -> { Phone.stop(); stopSelf() }
            else -> Phone.start(this)
        }
        return START_STICKY
    }

    override fun onDestroy() {
        instance = null
        scope.cancel()
        super.onDestroy()
    }

    /** Microphone type only while a call runs; Android forbids starting it from the background. */
    private fun foreground(withMic: Boolean) {
        val n = status(Phone.conn.value, Phone.call.value, Phone.me.value?.first)
        val mic = withMic && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val base = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        val micType = if (mic && Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
        try {
            ServiceCompat.startForeground(this, ID_STATUS, n, base or micType)
        } catch (e: Exception) {
            ServiceCompat.startForeground(this, ID_STATUS, n, base)
        }
    }

    private fun open(action: String? = null, req: Int = 0) = PendingIntent.getActivity(
        this, req,
        Intent().setComponent(ComponentName(this, if (action == ACTION_ACCEPT) MainActivity.ACCEPT_ALIAS else MainActivity::class.java.name))
            .setAction(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun service(action: String, req: Int) = PendingIntent.getService(
        this, req, Intent(this, PhoneService::class.java).setAction(action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun status(c: Conn, call: CallState, number: String?): Notification {
        val text = when {
            call.phase == Phase.Active -> "Im Gespräch mit ${Book.nameFor(call.peer, call.peerName)}"
            call.phase != Phase.Idle -> "Anruf…"
            c == Conn.Online -> "Erreichbar unter $number"
            c == Conn.Connecting -> "Verbinde mit Server…"
            else -> "Offline – Tailscale an?"
        }
        val b = Notification.Builder(this, CH_STATUS)
            .setSmallIcon(R.drawable.ic_call)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setContentIntent(open())
            .setOngoing(true)
            .setShowWhen(false)
        if (call.phase == Phase.Active || call.phase == Phase.Outgoing || call.phase == Phase.Connecting)
            b.addAction(Notification.Action.Builder(null, "Auflegen", service(ACTION_HANGUP, 11)).build())
        return b.build()
    }

    private fun incoming(call: CallState): Notification {
        val name = Book.nameFor(call.peer, call.peerName)
        val accept = open(ACTION_ACCEPT, 2)
        val decline = service(ACTION_DECLINE, 3)
        val b = Notification.Builder(this, CH_CALL)
            .setSmallIcon(R.drawable.ic_call)
            .setContentTitle(name)
            .setContentText("${call.peer} ruft an")
            .setCategory(Notification.CATEGORY_CALL)
            .setFullScreenIntent(open(null, 1), true)
            .setContentIntent(open(null, 1))
            .setOngoing(true)
        if (Build.VERSION.SDK_INT >= 31) {
            b.setStyle(Notification.CallStyle.forIncomingCall(Person.Builder().setName(name).build(), decline, accept))
        } else {
            b.addAction(Notification.Action.Builder(null, "Ablehnen", decline).build())
            b.addAction(Notification.Action.Builder(null, "Annehmen", accept).build())
        }
        return b.build()
    }

    companion object {
        const val CH_STATUS = "status"
        const val CH_CALL = "calls"
        const val ID_STATUS = 1
        const val ID_CALL = 2
        const val ACTION_ACCEPT = "de.phoneipnumber.ACCEPT"
        const val ACTION_DECLINE = "de.phoneipnumber.DECLINE"
        const val ACTION_HANGUP = "de.phoneipnumber.HANGUP"
        const val ACTION_MIC = "de.phoneipnumber.MIC"
        const val ACTION_IDLE = "de.phoneipnumber.IDLE"
        const val ACTION_STOP = "de.phoneipnumber.STOP"

        @Volatile private var instance: PhoneService? = null
        private val main = Handler(Looper.getMainLooper())

        private fun send(ctx: Context, action: String?) {
            val i = Intent(ctx, PhoneService::class.java).setAction(action)
            runCatching { ctx.startForegroundService(i) }
        }

        /** Mode switch talks to the running service directly: startForegroundService from the background is forbidden. */
        private fun mode(ctx: Context, mic: Boolean) {
            val s = instance
            if (s != null) main.post { s.foreground(mic) } else if (mic) send(ctx, ACTION_MIC)
        }

        fun start(ctx: Context) = send(ctx, null)
        fun micMode(ctx: Context) = mode(ctx, true)
        fun idleMode(ctx: Context) = mode(ctx, false)
        fun stop(ctx: Context) = send(ctx, ACTION_STOP)
    }
}
