package de.phoneipnumber

import android.content.Context
import android.media.AudioManager
import android.media.RingtoneManager
import android.media.ToneGenerator
import android.os.VibrationEffect
import android.os.Vibrator
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.audio.JavaAudioDeviceModule
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

enum class Phase { Idle, Outgoing, Incoming, Connecting, Active }
enum class Conn { Offline, Connecting, Online }

data class CallState(
    val phase: Phase = Phase.Idle,
    val peer: String = "",
    val peerName: String = "",
    val callId: String = "",
    val since: Long = 0,
    val muted: Boolean = false,
    val speaker: Boolean = false,
    val code: String = "",
    val info: String = "",
    val incoming: Boolean = false,
)

/**
 * Signaling (WebSocket) + WebRTC audio. All state changes run on one thread ([post]).
 * Calls are relay-only via the server's TURN, media stays DTLS-SRTP end-to-end encrypted.
 */
object Phone {
    val conn = MutableStateFlow(Conn.Offline)
    val call = MutableStateFlow(CallState())
    val me = MutableStateFlow<Pair<String, String>?>(null) // number, username
    val sessionInvalid = MutableStateFlow(false)
    val notice = MutableStateFlow("") // e.g. "logged in elsewhere"

    private val exec = Executors.newSingleThreadScheduledExecutor()
    private fun post(f: () -> Unit) { exec.execute { runCatching(f).onFailure { it.printStackTrace() } } }
    private fun later(sec: Long, f: () -> Unit): ScheduledFuture<*> = exec.schedule({ runCatching(f) }, sec, TimeUnit.SECONDS)

    private lateinit var ctx: Context
    private var ws: WebSocket? = null
    private var want = false
    private var retry = 0
    private var ice: List<PeerConnection.IceServer> = emptyList()

    private var factory: PeerConnectionFactory? = null
    private var pc: PeerConnection? = null
    private var source: AudioSource? = null
    private var track: AudioTrack? = null
    private var remoteSdp = ""
    private var localSent = false
    private var timeout: ScheduledFuture<*>? = null

    private val audio get() = ctx.getSystemService(AudioManager::class.java)
    private var ringtone: android.media.Ringtone? = null
    private var tone: ToneGenerator? = null

    // ---------------- connection ----------------

    fun start(context: Context) = post {
        ctx = context.applicationContext
        want = true
        notice.value = ""
        open()
    }

    fun stop() = post {
        want = false
        end(send = true, info = "")
        ws?.close(1000, null)
        ws = null
        conn.value = Conn.Offline
        me.value = null
    }

    private fun open() {
        if (ws != null || Store.token.isEmpty() || Store.server.isEmpty()) return
        conn.value = Conn.Connecting
        val req = Request.Builder().url("${Api.ws()}://${Store.server}/api/ws")
            .header("Authorization", "Bearer ${Store.token}").build()
        ws = Api.client().newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) = post { retry = 0 }
            override fun onMessage(webSocket: WebSocket, text: String) = post {
                if (webSocket === ws) handle(JSONObject(text))
            }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = post { dropped(webSocket, code, reason) }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) =
                post { dropped(webSocket, response?.code ?: 0, "") }
        })
    }

    private fun dropped(w: WebSocket, code: Int, reason: String) {
        if (w !== ws) return
        ws = null
        conn.value = Conn.Offline
        when (code) {
            401, 403 -> { want = false; sessionInvalid.value = true; return }
            4001 -> { want = false; notice.value = if (reason.contains("elsewhere")) "Auf einem anderen Gerät angemeldet" else "Sitzung beendet"; end(false, ""); return }
        }
        if (want) {
            val delay = minOf(30L, 1L shl minOf(retry, 5))
            retry++
            later(delay) { open() }
        }
    }

    private fun send(type: String, extra: JSONObject.() -> Unit = {}) {
        val c = call.value
        val o = JSONObject().put("type", type).put("to", c.peer).put("callId", c.callId)
        o.extra()
        ws?.send(o.toString())
    }

    private fun handle(m: JSONObject) {
        val c = call.value
        val sameCall = m.optString("callId") == c.callId && m.optString("from") == c.peer
        when (m.optString("type")) {
            "hello", "ice" -> { // "ice" = refreshed TURN credentials every 6 h
                if (m.has("number")) me.value = m.getString("number") to m.getString("username")
                val list = m.getJSONArray("ice")
                ice = (0 until list.length()).map { i ->
                    val s = list.getJSONObject(i)
                    val urls = s.getJSONArray("urls").let { u -> (0 until u.length()).map { u.getString(it) } }
                    PeerConnection.IceServer.builder(urls).setUsername(s.getString("username"))
                        .setPassword(s.getString("credential")).createIceServer()
                }
                conn.value = Conn.Online
            }
            "call" -> incoming(m)
            "answer" -> if (sameCall && c.phase == Phase.Outgoing) {
                remoteSdp = m.getString("sdp")
                stopSounds()
                call.value = c.copy(phase = Phase.Connecting, info = "Verbinde…", peerName = m.optString("fromName"))
                pc?.setRemoteDescription(Sdp(), SessionDescription(SessionDescription.Type.ANSWER, remoteSdp))
            }
            "reject" -> if (sameCall) end(false, "Abgelehnt")
            "busy" -> if (sameCall) end(false, "Besetzt")
            "hangup" -> if (sameCall) end(false, "Aufgelegt")
            "unavailable" -> if (m.optString("callId") == c.callId) end(false, "Nicht erreichbar")
        }
    }

    // ---------------- call control (UI) ----------------

    fun dial(number: String) = post {
        if (call.value.phase != Phase.Idle) return@post
        if (conn.value != Conn.Online) { call.value = CallState(info = "Keine Verbindung zum Server"); return@post }
        if (number == me.value?.first) { call.value = CallState(info = "Das ist deine eigene Nummer"); return@post }
        call.value = CallState(Phase.Outgoing, peer = number, callId = UUID.randomUUID().toString(), info = "Klingelt…")
        PhoneService.micMode(ctx)
        newPeer()
        pc?.createOffer(Sdp(onCreate = { sdp -> pc?.setLocalDescription(Sdp(), sdp) }), MediaConstraints())
        ringback()
        timeout = later(45) { if (call.value.phase == Phase.Outgoing) end(true, "Keine Antwort") }
    }

    private fun incoming(m: JSONObject) {
        if (call.value.phase != Phase.Idle) {
            ws?.send(JSONObject().put("type", "busy").put("to", m.getString("from")).put("callId", m.optString("callId")).toString())
            return
        }
        remoteSdp = m.getString("sdp")
        call.value = CallState(Phase.Incoming, peer = m.getString("from"), peerName = m.optString("fromName"), callId = m.optString("callId"), incoming = true)
        ring()
        timeout = later(45) {
            if (call.value.phase == Phase.Incoming) { send("reject"); end(false, "Verpasster Anruf") }
        }
    }

    fun accept() = post {
        val c = call.value
        if (c.phase != Phase.Incoming) return@post
        stopSounds()
        call.value = c.copy(phase = Phase.Connecting, info = "Verbinde…")
        newPeer()
        pc?.setRemoteDescription(Sdp(onSet = {
            post { pc?.createAnswer(Sdp(onCreate = { sdp -> pc?.setLocalDescription(Sdp(), sdp) }), MediaConstraints()) }
        }), SessionDescription(SessionDescription.Type.OFFER, remoteSdp))
    }

    fun decline() = post { if (call.value.phase == Phase.Incoming) { send("reject"); end(false, "") } }

    fun hangup() = post { end(true, "") }

    fun toggleMute() = post {
        val c = call.value
        track?.setEnabled(c.muted)
        call.value = c.copy(muted = !c.muted)
    }

    @Suppress("DEPRECATION")
    fun toggleSpeaker() = post {
        val c = call.value
        audio.isSpeakerphoneOn = !c.speaker
        call.value = c.copy(speaker = !c.speaker)
    }

    fun clearInfo() { if (call.value.phase == Phase.Idle) call.value = CallState() }

    // ---------------- WebRTC ----------------

    private fun newPeer() {
        val f = factory ?: run {
            PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(ctx).createInitializationOptions())
            val adm = JavaAudioDeviceModule.builder(ctx)
                .setUseHardwareAcousticEchoCanceler(true)
                .setUseHardwareNoiseSuppressor(true)
                .createAudioDeviceModule()
            PeerConnectionFactory.builder().setAudioDeviceModule(adm).createPeerConnectionFactory().also { factory = it }
        }
        val cfg = PeerConnection.RTCConfiguration(ice).apply {
            iceTransportsType = PeerConnection.IceTransportsType.RELAY // only via own TURN inside Tailscale
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_ONCE
        }
        localSent = false
        pc = f.createPeerConnection(cfg, PeerObserver())
        source = f.createAudioSource(MediaConstraints())
        track = f.createAudioTrack("mic", source).also { pc?.addTrack(it, listOf("call")) }
        audio.mode = AudioManager.MODE_IN_COMMUNICATION
        // Fallback if ICE gathering never reports COMPLETE.
        later(4) { sendLocal() }
    }

    /** Non-trickle: send the SDP once all relay candidates are inside it. */
    private fun sendLocal() {
        val desc = pc?.localDescription ?: return
        if (localSent) return
        when (call.value.phase) {
            Phase.Outgoing -> send("call") { put("sdp", desc.description) }
            Phase.Connecting -> if (desc.type == SessionDescription.Type.ANSWER) send("answer") { put("sdp", desc.description) } else return
            else -> return
        }
        localSent = true
    }

    private fun connected() {
        val c = call.value
        if (c.phase != Phase.Connecting) return
        timeout?.cancel(false)
        val code = safetyCode(pc?.localDescription?.description.orEmpty(), remoteSdp)
        call.value = c.copy(phase = Phase.Active, since = System.currentTimeMillis(), code = code, info = "")
    }

    private fun end(send: Boolean, info: String) {
        val c = call.value
        if (c.phase == Phase.Idle) return
        if (send) send("hangup")
        val kind = when {
            !c.incoming -> Book.Kind.Out
            c.since > 0 -> Book.Kind.In
            else -> Book.Kind.Missed
        }
        Book.addHistory(c.peer, c.peerName, kind)
        timeout?.cancel(false)
        stopSounds()
        pc?.let { runCatching { it.close(); it.dispose() } }
        runCatching { track?.dispose() }
        runCatching { source?.dispose() }
        pc = null; track = null; source = null
        @Suppress("DEPRECATION")
        runCatching { audio.isSpeakerphoneOn = false; audio.mode = AudioManager.MODE_NORMAL }
        call.value = CallState(info = info)
        PhoneService.idleMode(ctx)
    }

    private class PeerObserver : PeerConnection.Observer {
        override fun onIceGatheringChange(s: PeerConnection.IceGatheringState) {
            if (s == PeerConnection.IceGatheringState.COMPLETE) post { sendLocal() }
        }
        override fun onIceConnectionChange(s: PeerConnection.IceConnectionState) = post {
            when (s) {
                PeerConnection.IceConnectionState.CONNECTED, PeerConnection.IceConnectionState.COMPLETED -> connected()
                PeerConnection.IceConnectionState.FAILED -> end(true, "Verbindung fehlgeschlagen")
                else -> {}
            }
        }
        override fun onSignalingChange(s: PeerConnection.SignalingState) {}
        override fun onIceConnectionReceivingChange(b: Boolean) {}
        override fun onIceCandidate(c: IceCandidate) {}
        override fun onIceCandidatesRemoved(c: Array<out IceCandidate>) {}
        override fun onAddStream(s: MediaStream) {}
        override fun onRemoveStream(s: MediaStream) {}
        override fun onDataChannel(d: DataChannel) {}
        override fun onRenegotiationNeeded() {}
    }

    private class Sdp(
        val onCreate: (SessionDescription) -> Unit = {},
        val onSet: () -> Unit = {},
    ) : SdpObserver {
        override fun onCreateSuccess(d: SessionDescription) = post { onCreate(d) }
        override fun onSetSuccess() = onSet()
        override fun onCreateFailure(e: String) = post { end(true, "Fehler: $e") }
        override fun onSetFailure(e: String) = post { end(true, "Fehler: $e") }
    }

    /**
     * Both sides hash the two DTLS fingerprints (sorted) -> same 6 digits.
     * Different digits = someone is in the middle.
     */
    fun safetyCode(localSdp: String, remote: String): String {
        val re = Regex("a=fingerprint:\\S+ (\\S+)")
        val joined = listOf(localSdp, remote).map { re.find(it)?.groupValues?.get(1).orEmpty() }.sorted().joinToString("|")
        val h = MessageDigest.getInstance("SHA-256").digest(joined.toByteArray())
        val n = (((h[0].toInt() and 0xff) shl 16) or ((h[1].toInt() and 0xff) shl 8) or (h[2].toInt() and 0xff)) % 1_000_000
        return "%03d %03d".format(n / 1000, n % 1000)
    }

    // ---------------- sounds ----------------

    private fun ring() {
        runCatching {
            ringtone = RingtoneManager.getRingtone(ctx, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE))?.apply {
                isLooping = true
                play()
            }
        }
        runCatching {
            ctx.getSystemService(Vibrator::class.java)?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 800, 800), 0))
        }
    }

    private fun ringback() {
        runCatching { tone = ToneGenerator(AudioManager.STREAM_VOICE_CALL, 70).apply { startTone(ToneGenerator.TONE_SUP_RINGTONE) } }
    }

    private fun stopSounds() {
        runCatching { ringtone?.stop() }
        ringtone = null
        runCatching { ctx.getSystemService(Vibrator::class.java)?.cancel() }
        runCatching { tone?.stopTone(); tone?.release() }
        tone = null
    }
}
