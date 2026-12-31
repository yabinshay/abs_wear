package dev.koit.abs_wear

import android.content.Context
import android.content.Intent
import android.util.Log
import android.os.Handler
import android.os.Looper
import java.lang.ref.WeakReference
import androidx.wear.tiles.TileService
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** The "Continue listening" tile's link to Dart: the book a tap asked for, and tile refreshes. */
object ContinueTile {
    const val EXTRA_ITEM = "dev.koit.abs_wear.tile_item"
    const val EXTRA_EPISODE = "dev.koit.abs_wear.tile_episode"

    private var channel: MethodChannel? = null
    private var pending: Map<String, String?>? = null

    data class Playback(val book: Book, val playing: Boolean, val progress: Float? = null,
                        val sleepMinutes: Int? = null, val chapter: String? = null)

    @Volatile
    var playback: Playback? = null
        private set
    private var engine: WeakReference<FlutterEngine>? = null

    /** Shared engine, not an Activity. Retry only while the Dart handler starts. */
    fun dispatch(context: Context, args: Map<String, String?>, existingOnly: Boolean = false,
                 done: (Boolean) -> Unit) {
        val main = Handler(Looper.getMainLooper())
        main.post {
            try {
                val e = engine?.get() ?: if (existingOnly) { done(false); return@post }
                    else com.ryanheise.audioservice.AudioServicePlugin.getFlutterEngine(context)
                register(e, context)
                val control = MethodChannel(e.dartExecutor.binaryMessenger, "continue_tile_control")
                var attempts = 0
                var finished = false
                fun finish(ok: Boolean) {
                    if (finished) return
                    finished = true
                    done(ok)
                }
                main.postDelayed({ finish(false) }, 85000)
                fun send() {
                    if (finished) return
                    control.invokeMethod("control", args, object : MethodChannel.Result {
                        override fun success(result: Any?) = finish(result == true)
                        override fun error(code: String, message: String?, details: Any?) = finish(false)
                        override fun notImplemented() {
                            if (++attempts < 80) main.postDelayed({ send() }, 250)
                            else finish(false)
                        }
                    })
                }
                send()
            } catch (e: RuntimeException) {
                Log.w("ContinueTile", "Tile control could not start", e)
                done(false)
            }
        }
    }

    fun shelf(context: Context): String? {
        val prefs = context.getSharedPreferences("FlutterSharedPreferences", Context.MODE_PRIVATE)
        return if (prefs.getString("flutter.token", null).isNullOrEmpty()) null
            else prefs.getString("flutter.tileShelf", null)?.takeIf { it.isNotEmpty() }
    }

    fun selected(context: Context): Book? =
        if (shelf(context) == null) null else playback?.book ?: cachedBook(context)


    fun register(flutterEngine: FlutterEngine, context: Context) {
        if (engine?.get() !== flutterEngine) {
            engine = WeakReference(flutterEngine)
            AudioOutput.register(flutterEngine, context)
            MethodChannel(flutterEngine.dartExecutor.binaryMessenger, "network_lock")
                .setMethodCallHandler { call, result ->
                    when (call.method) {
                        "acquire" -> result.success(NetworkLock.acquire(context))
                        "release" -> { NetworkLock.release(context); result.success(true) }
                        else -> result.notImplemented()
                    }
                }
            flutterEngine.addEngineLifecycleListener(object : FlutterEngine.EngineLifecycleListener {
                override fun onPreEngineRestart() { setPlaying(context, null); NetworkLock.release(context) }
                override fun onEngineWillDestroy() {
                    setPlaying(context, null)
                    NetworkLock.release(context)
                    if (engine?.get() === flutterEngine) engine = null
                }
            })
        }
        channel = MethodChannel(flutterEngine.dartExecutor.binaryMessenger, "continue_tile").apply {
            setMethodCallHandler { call, result ->
                when (call.method) {
                    "take" -> {
                        result.success(pending)
                        pending = null
                    }
                    "playing" -> {
                        setPlaying(
                            context,
                            call.argument<String>("id")?.let {
                                Book(
                                    id = it,
                                    episodeId = call.argument("episodeId"),
                                    title = call.argument<String>("title") ?: "",
                                    author = call.argument<String>("author") ?: "",
                                )
                            },
                        )
                        result.success(null)
                    }
                    "current" -> {
                        val book = call.argument<String>("id")?.let {
                            Book(it, call.argument("episodeId"),
                                call.argument<String>("title") ?: "",
                                call.argument<String>("author") ?: "")
                        }
                        setCurrent(context, book, call.argument<Boolean>("playing") == true,
                            call.argument<Number>("progress")?.toFloat(), call.argument<Number>("sleepMinutes")?.toInt(), call.argument<String>("chapter"))
                        result.success(null)
                    }
                    "mediaVolume" -> {
                        val command = call.argument<String>("command")
                        if (command != null) TileControlService.adjustVolume(context, command)
                        result.success(TileControlService.volume(context))
                    }
                    "supportsProgress" -> result.success(true)
                    "cacheProgress" -> {
                        val key = call.argument<String>("shelf")
                        val id = call.argument<String>("id")
                        val ratio = call.argument<Number>("progress")?.toFloat()
                        if (key != null && key == shelf(context) && id != null &&
                            ratio != null && ratio.isFinite()) {
                            val book = Book(id, call.argument("episodeId"), "", "")
                            // Live playback is authoritative, never overwrite its reading.
                            if (playback?.book?.let { it.id == book.id && it.episodeId == book.episodeId } != true) {
                                storeProgress(context, key, book, ratio, "shelf")
                                requestUpdate(context)
                            }
                        }
                        result.success(null)
                    }
                    "hasArtwork" -> {
                        result.success(TileArtwork.has(context, call.argument<String>("scope"), call.argument<String>("id")))
                    }
                    "cacheArtwork" -> {
                        val scope = call.argument<String>("scope")
                        val id = call.argument<String>("id")
                        val bytes = call.argument<ByteArray>("bytes")
                        kotlin.concurrent.thread {
                            val saved = TileArtwork.save(context, scope, id, bytes)
                            if (saved) requestUpdate(context)
                            Handler(Looper.getMainLooper()).post { result.success(saved) }
                        }
                    }
                    "refresh" -> {
                        requestUpdate(context)
                        result.success(null)
                    }
                    else -> result.notImplemented()
                }
            }
        }
    }

    /** Keeps a tile tap's book for Dart and tells a running app; [fresh] is false for a restored activity. */
    fun onLaunch(intent: Intent?, fresh: Boolean) {
        val id = intent?.getStringExtra(EXTRA_ITEM) ?: return
        val episode = intent.getStringExtra(EXTRA_EPISODE)
        intent.removeExtra(EXTRA_ITEM)
        intent.removeExtra(EXTRA_EPISODE)
        if (!fresh || intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        pending = mapOf("id" to id, "episodeId" to episode)
        channel?.invokeMethod("open", null)
    }

    fun setPlaying(context: Context, book: Book?) {
        setCurrent(context, book, book != null)
    }

    private fun setCurrent(context: Context, book: Book?, playing: Boolean,
                           progress: Float? = null, sleepMinutes: Int? = null, chapter: String? = null) {
        val ratio = progress?.takeIf { it.isFinite() }?.coerceIn(0f, 1f)
        val state = book?.let { Playback(it, playing, ratio, sleepMinutes?.coerceIn(1, 60), chapter?.take(160)) }
        if (playback == state) return
        playback = state
        val key = shelf(context)
        if (book != null && key != null && ratio != null) storeProgress(context, key, book, ratio, "current")
        requestUpdate(context)
    }

    // Two bounded snapshots, scoped to the authenticated shelf and book/episode.
    private fun storeProgress(context: Context, key: String, book: Book, ratio: Float, slot: String) {
        context.getSharedPreferences("tile_progress", Context.MODE_PRIVATE).edit().putString(slot,
            JSONObject().put("shelf", key).put("id", book.id)
                .put("episode", book.episodeId ?: "").put("ratio", ratio.coerceIn(0f, 1f).toDouble())
                .put("updated", System.currentTimeMillis()).toString()).apply()
    }

    fun progress(context: Context, book: Book?): Float? {
        val key = shelf(context) ?: return null
        if (book == null) return null
        val live = playback
        if (live != null && live.book == book && live.progress != null) return live.progress
        val prefs = context.getSharedPreferences("tile_progress", Context.MODE_PRIVATE)
        return listOf("current", "shelf").mapNotNull { slot ->
            try {
                val o = JSONObject(prefs.getString(slot, null) ?: return@mapNotNull null)
                if (o.optString("shelf") != key || o.optString("id") != book.id ||
                    o.optString("episode") != (book.episodeId ?: "")) null
                else o.optDouble("ratio").toFloat().takeIf { it.isFinite() }
                    ?.let { o.optLong("updated") to it.coerceIn(0f, 1f) }
            } catch (_: Exception) { null }
        }.maxByOrNull { it.first }?.second
    }

    fun requestUpdate(context: Context) {
        // Also runs while the engine shuts down; a stale tile beats a crash.
        try {
            TileService.getUpdater(context).requestUpdate(ContinueTileService::class.java)
        } catch (e: RuntimeException) {
            Log.w("ContinueTile", "Tile update failed", e)
        }
    }

    data class Book(val id: String, val episodeId: String?, val title: String, val author: String)

    /** First book of the cached Continue Listening shelf (JsonCache in Dart), or null when logged out or empty. */
    fun cachedBook(context: Context): Book? = try {
        readCachedBook(context)
    } catch (e: Exception) {
        null
    }

    private fun readCachedBook(context: Context): Book? {
        // Legacy shared_preferences: this file, keys prefixed "flutter.".
        val prefs = context.getSharedPreferences("FlutterSharedPreferences", Context.MODE_PRIVATE)
        if (prefs.getString("flutter.token", null).isNullOrEmpty()) return null
        // The signed-in user's JsonCache key, set by LibraryPage and removed on logout and login.
        val key = prefs.getString("flutter.tileShelf", null)
        if (key.isNullOrEmpty()) return null
        // File name as in JsonCache._fileName.
        val file = File(File(context.filesDir, "json_cache"), key.replace(Regex("[^A-Za-z0-9_-]"), "_") + ".json")
        if (!file.isFile) return null
        val books = JSONArray(file.readText())
        for (i in 0 until books.length()) {
            val book = books.optJSONObject(i) ?: continue
            val id = book.optString("i")
            if (id.isEmpty()) continue
            return Book(
                id = id,
                episodeId = book.optString("e").ifEmpty { null },
                title = book.optString("t"),
                author = book.optString("a"),
            )
        }
        return null
    }
}
