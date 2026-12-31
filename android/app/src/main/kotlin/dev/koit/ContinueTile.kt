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
import java.io.File

/** The "Continue listening" tile's link to Dart: the book a tap asked for, and tile refreshes. */
object ContinueTile {
    const val EXTRA_ITEM = "dev.koit.abs_wear.tile_item"
    const val EXTRA_EPISODE = "dev.koit.abs_wear.tile_episode"

    private var channel: MethodChannel? = null
    private var pending: Map<String, String?>? = null

    data class Playback(val book: Book, val playing: Boolean)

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
                        setCurrent(context, book, call.argument<Boolean>("playing") == true)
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
                            if (TileArtwork.save(context, scope, id, bytes)) requestUpdate(context)
                            result.success(null)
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

    private fun setCurrent(context: Context, book: Book?, playing: Boolean) {
        val state = book?.let { Playback(it, playing) }
        if (playback == state) return
        playback = state
        requestUpdate(context)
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
