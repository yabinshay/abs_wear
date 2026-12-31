package dev.koit.abs_wear

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.media.AudioManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import java.util.UUID
import kotlin.math.roundToInt

/** Handles explicit, immutable, user-tapped commands and starts no Activity. */
class TileControlService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private var pending = 0
    private var latestStartId = 0
    private val stop = Runnable { if (pending == 0) stopSelf(latestStartId) }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        main.removeCallbacks(stop)
        val args = parse(intent?.dataString)
        val notificationManager = getSystemService(NotificationManager::class.java)
        notificationManager?.createNotificationChannel(NotificationChannel(
            CHANNEL, applicationInfo.loadLabel(packageManager), NotificationManager.IMPORTANCE_LOW))
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(applicationInfo.loadLabel(packageManager))
            .setOngoing(true).setShowWhen(false).build()
        try {
            startForeground(NOTIFICATION, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } catch (e: RuntimeException) {
            Log.w("TileControl", "Foreground handoff unavailable", e)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (args == null || !matches(this, args) || (!isVolume(args["command"]) && !consume(this, args["nonce"]!!))) {
            ContinueTile.requestUpdate(this)
            if (pending == 0) main.postDelayed(stop, 500)
            return START_NOT_STICKY
        }
        if (adjustVolume(this, args["command"])) {
            ContinueTile.requestUpdate(this)
            if (pending == 0) main.postDelayed(stop, 500)
            return START_NOT_STICKY
        }
        pending++
        ContinueTile.dispatch(applicationContext, args) {
            main.post {
                pending--
                ContinueTile.requestUpdate(applicationContext)
                // Let audio_service claim its own media playback foreground service.
                if (pending == 0) main.postDelayed(stop, 2000)
            }
        }
        return START_NOT_STICKY
    }

    companion object {
        private const val CHANNEL = "tile_playback_handoff"
        private const val NOTIFICATION = 9135
        private val commands = setOf("play", "pause", "previous", "next", "volume_down", "volume_up", "sleep")

        /** One native media volume step; works even before a player is loaded. */
        private fun isVolume(command: String?) = command == "volume_up" || command == "volume_down"

        fun volume(context: Context): Int? = try {
            val audio = context.getSystemService(AudioManager::class.java)
            val stream = AudioManager.STREAM_MUSIC
            if (audio == null) null else (audio.getStreamVolume(stream) * 100f / audio.getStreamMaxVolume(stream).coerceAtLeast(1) + 0.5f).toInt()
        } catch (_: RuntimeException) { null }

        private var targetPercent: Double? = null
        private var settledVolume: Int? = null
        private var settledMax: Int? = null

        @Synchronized
        fun adjustVolume(context: Context, command: String?): Boolean {
            val direction = when (command) {
                "volume_down" -> AudioManager.ADJUST_LOWER
                "volume_up" -> AudioManager.ADJUST_RAISE
                else -> return false
            }
            try {
                val audio = context.getSystemService(AudioManager::class.java) ?: return true
                val stream = AudioManager.STREAM_MUSIC
                val old = audio.getStreamVolume(stream)
                val max = audio.getStreamMaxVolume(stream).coerceAtLeast(1)
                // Keep the desired 5% increments across hardware rounding.
                // A different stream level/max means another control or route changed.
                val base = if (old == settledVolume && max == settledMax)
                    targetPercent ?: (old * 100.0 / max)
                else old * 100.0 / max
                val desired = (base + direction * 5.0).coerceIn(0.0, 100.0)
                val target = (desired * max / 100.0).roundToInt().coerceIn(0, max)
                // Wear OS can launch its full-screen volume panel for FLAG_SHOW_UI.
                // Adjust the routed media stream silently; the tile/player show the level.
                if (audio.isVolumeFixed) {
                    // Fixed-volume outputs may ignore system changes.
                    if (target != old) audio.adjustStreamVolume(stream, direction, 0)
                } else if (target != old) {
                    audio.setStreamVolume(stream, target, 0)
                }
                targetPercent = desired
                settledVolume = audio.getStreamVolume(stream)
                settledMax = max
                val app = context.applicationContext
                Handler(Looper.getMainLooper()).postDelayed({ ContinueTile.requestUpdate(app) }, 350)
            } catch (e: RuntimeException) { Log.w("TileControl", "Media volume unavailable", e) }
            return true
        }

        fun clickId(shelf: String, book: ContinueTile.Book, command: String): String =
            listOf("ctrl", UUID.randomUUID().toString(), command, shelf, book.id, book.episodeId ?: "")
                .joinToString("|") { Uri.encode(it) }

        fun pendingIntent(context: Context, click: String): PendingIntent =
            PendingIntent.getForegroundService(context, click.hashCode(),
                Intent(context, TileControlService::class.java).setData(Uri.parse("abs-tile:" + Uri.encode(click))),
                PendingIntent.FLAG_IMMUTABLE or (if (isVolume(parseClick(click)?.get("command"))) 0 else PendingIntent.FLAG_ONE_SHOT))

        private fun parse(data: String?): Map<String, String?>? {
            if (data == null || !data.startsWith("abs-tile:")) return null
            return parseClick(Uri.decode(data.removePrefix("abs-tile:")))
        }

        private fun parseClick(click: String): Map<String, String?>? {
            val parts = click.split("|", limit = 6).map { Uri.decode(it) }
            if (parts.size != 6 || parts[0] != "ctrl" || parts[2] !in commands || parts[4].isEmpty()) return null
            return mapOf("nonce" to parts[1], "command" to parts[2], "shelf" to parts[3],
                "id" to parts[4], "episodeId" to parts[5].ifEmpty { null })
        }

        private fun matches(context: Context, args: Map<String, String?>): Boolean {
            if (ContinueTile.shelf(context) != args["shelf"]) return false
            val book = ContinueTile.selected(context) ?: return false
            return book.id == args["id"] && book.episodeId == args["episodeId"]
        }

        @Synchronized
        private fun consume(context: Context, nonce: String): Boolean {
            val prefs = context.getSharedPreferences("tile_controls", Context.MODE_PRIVATE)
            val seen = prefs.getString("seen", "")!!.split(",").filter { it.isNotEmpty() }
            if (nonce in seen) return false
            prefs.edit().putString("seen", (seen.takeLast(63) + nonce).joinToString(",")).apply()
            return true
        }

        /** Older renderers use a LoadAction and send its ID in the next TileRequest. */
        fun fallback(context: Context, click: String) {
            val args = parseClick(click) ?: return
            if (!matches(context, args)) return
            val prefs = context.getSharedPreferences("tile_controls", Context.MODE_PRIVATE)
            if (args["nonce"] in prefs.getString("seen", "")!!.split(",")) return
            if (isVolume(args["command"])) {
                if (consume(context, args["nonce"]!!)) adjustVolume(context, args["command"])
                return
            }
            try {
                context.startForegroundService(Intent(context, TileControlService::class.java)
                    .setData(Uri.parse("abs-tile:" + Uri.encode(click))))
            } catch (_: RuntimeException) {
                // Android may restrict cold starts for legacy renderers. A running
                // audio engine can still handle the command without an Activity.
                if (consume(context, args["nonce"]!!)) {
                    if (adjustVolume(context, args["command"])) {
                        ContinueTile.requestUpdate(context)
                        return
                    }
                    ContinueTile.dispatch(context, args, existingOnly = true) {
                        ContinueTile.requestUpdate(context)
                    }
                }
            }
        }
    }
}
