package com.ozan.popcorn

import android.app.Activity
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.Base64
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.ServerSocket
import java.net.Socket
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.concurrent.Executors
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Popcorn on the phone talks to this one directly, inside the home's own network. They get to know each other once, by a code that is shown on
 * the TV; from then on everything between them is locked with a key that only the two have.
 *
 * One question for each connection, every message with its length before it (four bytes):
 *   TV:    {"app":"popcorn","hi":16 random bytes,"pub":a key for the first meeting, only while its page is open}
 *   phone: "p", the length of its key (two bytes), its key, then the locked question; or "t" and the locked question
 *   TV:    the locked answer
 * What is locked carries "hi" with it, so that a question can't be sent again by someone who listened.
 */
object Link {
    private const val PORT = 47815
    private val random = SecureRandom()
    private val main = Handler(Looper.getMainLooper())
    private lateinit var app: Application
    private var started = false
    /** Six digits, while the page that shows them is open. */
    @Volatile var code: String? = null; private set
    private var wrong = 0
    /** The page that waits for the phone wants to know. */
    var met: ((String, Int) -> Unit)? = null
    var changed: (() -> Unit)? = null
    /** Pages of this app on the screen. */
    var shown = 0; private set

    val phone get() = Prefs.text("linkPhone", "").takeIf { it.isNotEmpty() }
    private val token get() = Prefs.text("linkToken", "").takeIf { it.isNotEmpty() }?.let { Base64.decode(it, Base64.NO_WRAP) }
    /** Newer Androids don't let an app open itself from behind, unless the owner allowed it. */
    val mayOpen get() = Build.VERSION.SDK_INT < 29 || Settings.canDrawOverlays(app)

    fun init(a: Application) {
        app = a
        a.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(x: Activity) { shown++; start(); LinkService.keep(x) }
            override fun onActivityStopped(x: Activity) { shown-- }
            override fun onActivityCreated(x: Activity, b: Bundle?) {}
            override fun onActivityResumed(x: Activity) {}
            override fun onActivityPaused(x: Activity) {}
            override fun onActivitySaveInstanceState(x: Activity, b: Bundle) {}
            override fun onActivityDestroyed(x: Activity) {}
        })
    }

    fun openMeeting(): String { wrong = 0; return "%06d".format(java.util.Locale.US, random.nextInt(1_000_000)).also { code = it } }
    fun closeMeeting() { code = null }
    fun forget() { Prefs.put("linkToken", ""); Prefs.put("linkPhone", ""); app.stopService(Intent(app, LinkService::class.java)) }

    @Synchronized fun start() {
        if (started) return
        started = true
        Thread({
            val server = runCatching { ServerSocket(PORT) }.recoverCatching { ServerSocket(0) }.getOrNull() ?: run { started = false; return@Thread }
            announce(server.localPort)
            val pool = Executors.newFixedThreadPool(3)
            while (true) { val s = runCatching { server.accept() }.getOrNull() ?: break; pool.execute { runCatching { s.use(::serve) } } }
            started = false
        }, "link").apply { isDaemon = true }.start()
    }

    /** So that the phone finds it without an address. */
    private fun announce(port: Int) = runCatching {
        val info = NsdServiceInfo().apply { serviceName = "Popcorn ${Build.MODEL}".take(60); serviceType = "_popcorn._tcp"; this.port = port }
        (app.getSystemService(Context.NSD_SERVICE) as NsdManager).registerService(info, NsdManager.PROTOCOL_DNS_SD, object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(i: NsdServiceInfo) {}
            override fun onRegistrationFailed(i: NsdServiceInfo, e: Int) {}
            override fun onServiceUnregistered(i: NsdServiceInfo) {}
            override fun onUnregistrationFailed(i: NsdServiceInfo, e: Int) {}
        })
    }

    private fun DataOutputStream.message(d: ByteArray) { writeInt(d.size); write(d); flush() }
    private fun DataInputStream.message(): ByteArray { val n = readInt(); require(n in 1..2_000_000); return ByteArray(n).also { readFully(it) } }

    private fun lock(d: ByteArray, key: ByteArray, about: ByteArray): ByteArray {
        val iv = ByteArray(12).also(random::nextBytes)
        return iv + Cipher.getInstance("AES/GCM/NoPadding").run { init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv)); updateAAD(about); doFinal(d) }
    }
    private fun unlock(d: ByteArray, key: ByteArray, about: ByteArray): ByteArray? = runCatching {
        Cipher.getInstance("AES/GCM/NoPadding").run { init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, d, 0, 12)); updateAAD(about); doFinal(d, 12, d.size - 12) }
    }.getOrNull()

    private fun serve(s: Socket) {
        s.soTimeout = 20_000
        val i = DataInputStream(s.getInputStream().buffered()); val o = DataOutputStream(s.getOutputStream().buffered())
        val hi = ByteArray(16).also(random::nextBytes); val now = code
        val pair = now?.let { KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair() }
        o.message(JSONObject().put("app", "popcorn").put("v", 1).put("name", Build.MODEL).put("hi", Base64.encodeToString(hi, Base64.NO_WRAP))
            .put("pub", pair?.let { Base64.encodeToString(it.public.encoded, Base64.NO_WRAP) } ?: "").toString().toByteArray())
        val m = i.message(); val key: ByteArray; val from: Int
        val first = m[0] == 'p'.code.toByte()
        if (first) {
            if (pair == null || now == null) return o.message("""{"error":"closed"}""".toByteArray())
            val n = ((m[1].toInt() and 255) shl 8) or (m[2].toInt() and 255); from = 3 + n
            val theirs = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(m.copyOfRange(3, from)))
            val shared = KeyAgreement.getInstance("ECDH").apply { init(pair.private); doPhase(theirs, true) }.generateSecret()
            key = MessageDigest.getInstance("SHA-256").digest(shared + "popcorn$now".toByteArray())
        } else { from = 1; key = token ?: return o.message("""{"error":"stranger"}""".toByteArray()) }
        val asked = unlock(m.copyOfRange(from, m.size), key, hi + 1.toByte())
        if (asked == null) {
            // A code can't be guessed: after a few tries there is another one.
            if (first && ++wrong >= 5) { openMeeting(); main.post { changed?.invoke() } }
            return o.message((if (first) """{"error":"code"}""" else """{"error":"stranger"}""").toByteArray())
        }
        val q = JSONObject(String(asked))
        val a = if (first) meet(q) else answer(q)
        o.message(lock(a.toString().toByteArray(), key, hi + 2.toByte()))
    }

    private fun meet(q: JSONObject): JSONObject {
        val t = q.optString("token")
        if (Base64.decode(t, Base64.NO_WRAP).size != 32) return JSONObject().put("error", "token")
        // One key for the whole home: the first one stays, and whoever comes later takes it. So the phone and the iPad both know this TV.
        if (token == null) Prefs.put("linkToken", t)
        Prefs.put("linkPhone", q.optString("phone").ifEmpty { "האייפון" })
        code = null
        val n = learn(q)
        main.post { met?.invoke(phone ?: "iPhone", n); LinkService.keep(app) }
        return JSONObject().put("ok", true).put("token", Prefs.text("linkToken", t)).put("addons", n).put("mayOpen", mayOpen).put("gemini", Gemini.on)
    }

    private fun learn(q: JSONObject): Int {
        q.optJSONObject("prefs")?.let(Prefs::take)
        if (q.has("gemini")) Gemini.put(q.optString("gemini"))
        if (q.has("font")) Prefs.font(q.optString("font"))
        return q.optJSONArray("addons")?.objects()?.let { runBlocking { Addons.take(it) } } ?: Addons.list.size
    }

    private fun answer(q: JSONObject): JSONObject = when (q.optString("op")) {
        "addons" -> JSONObject().put("ok", true).put("addons", learn(q)).put("gemini", Gemini.on).put("font", true)
        "sync" -> {
            q.optJSONArray("spots")?.objects()?.let(Store::merge)
            // What is told is gathered first: what came just now isn't sent back.
            val lists = q.optLong("lists"); val votes = Store.votesSince(lists); val stars = Store.starsSince(lists)
            Store.mergeLists(q.optJSONArray("votes")?.objects().orEmpty(), q.optJSONArray("stars")?.objects().orEmpty())
            JSONObject().put("ok", true).put("time", System.currentTimeMillis()).put("spots", JSONArray(Store.since(q.optLong("since")))).put("votes", JSONArray(votes)).put("stars", JSONArray(stars)).put("now", onMain { Playing.now?.json(false) } ?: JSONObject.NULL)
        }
        // The keys of the small remote on the phone.
        "do" -> onMain { q.optInt("island", 0).takeIf { it > 0 }?.let(Playing::shown); Playing.now?.let { p -> p.act(q.optString("act")); p.json(false) } }?.let { JSONObject().put("ok", true).put("now", it) } ?: JSONObject().put("error", "nothing")
        // The phone goes on with it.
        "take" -> onMain { Playing.now?.let { p -> val j = p.json(true); p.leave(); j } }?.put("ok", true) ?: JSONObject().put("error", "nothing")
        "play" -> when {
            Addons.usable.isEmpty() && q.optJSONObject("source") == null -> JSONObject().put("error", "addons")
            shown <= 0 && !mayOpen -> JSONObject().put("error", "closed")
            else -> {
                val t = Title.saved(q.getJSONObject("t")); val n = q.optInt("e")
                val e = if (n > 0) Episode(q.optInt("s"), n, q.text("name"), null, q.optInt("minutes"), null) else null
                main.post { PlayerActivity.open(app, Order(t, e, q.optDouble("at", -1.0).takeIf { it >= 0 }, q.optJSONObject("source"), q.optJSONObject("words"))) }
                JSONObject().put("ok", true)
            }
        }
        else -> JSONObject().put("error", "unknown")
    }

    private fun <T> onMain(f: () -> T): T? {
        val task = java.util.concurrent.FutureTask(f)
        main.post(task)
        return runCatching { task.get(4, java.util.concurrent.TimeUnit.SECONDS) }.getOrNull()
    }
}

/** What plays right now, for whoever asks. */
interface Playing {
    fun json(source: Boolean): JSONObject
    fun leave()
    fun act(what: String)
    companion object {
        var now: Playing? = null
        private var isle = 0; private var at = -100_000L
        /** Popcorn on a phone shows the film in its island. The remote on that phone hears of it here, so that there is only one. */
        fun shown(phone: Int) { isle = phone; at = android.os.SystemClock.elapsedRealtime() }
        fun island(): Int? = isle.takeIf { android.os.SystemClock.elapsedRealtime() - at < 50_000 }
    }
}

/** Keeps this app reachable for the phone also when nobody looks at it. */
class LinkService : Service() {
    override fun onBind(i: Intent?): IBinder? = null
    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int { Link.start(); return START_STICKY }
    override fun onCreate() {
        super.onCreate()
        val m = getSystemService(NotificationManager::class.java)
        m.createNotificationChannel(NotificationChannel("link", "חיבור לאייפון", NotificationManager.IMPORTANCE_MIN))
        val n = Notification.Builder(this, "link").setSmallIcon(R.drawable.ic_play).setContentTitle("פופקורן").setContentText("מוכן להפעלה מהאייפון").setOngoing(true).build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(1, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) else startForeground(1, n)
    }

    companion object {
        fun keep(c: Context) {
            if (Link.phone == null || !Prefs.ready) return
            runCatching { c.startForegroundService(Intent(c, LinkService::class.java)) }
        }
    }
}

class Awake : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) { if (i.action == Intent.ACTION_BOOT_COMPLETED || i.action == Intent.ACTION_MY_PACKAGE_REPLACED) LinkService.keep(c); HomeRow.soon() }
}
