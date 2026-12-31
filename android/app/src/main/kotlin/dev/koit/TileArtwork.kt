package dev.koit.abs_wear

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.util.AtomicFile
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import kotlin.math.min

/** Small persisted thumbnails, scoped to the signed-in account. No network or tokens in the tile. */
internal object TileArtwork {
    private const val SIZE = 192
    private const val MAX_FILES = 12
    private const val MAX_BYTES = 1024 * 1024

    private fun activeScope(context: Context): String? {
        val prefs = context.getSharedPreferences("FlutterSharedPreferences", Context.MODE_PRIVATE)
        if (prefs.getString("flutter.token", null).isNullOrEmpty()) return null
        val key = prefs.getString("flutter.tileShelf", null) ?: return null
        return Regex("^shelf_(-?[0-9]+)_").find(key)?.groupValues?.get(1)
    }

    private fun digest(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it) }

    private fun dir(context: Context) = File(context.filesDir, "tile_artwork").apply { mkdirs() }

    private fun file(context: Context, scope: String, id: String) =
        File(dir(context), scope + "_" + digest(id.toByteArray()) + ".png")

    @Synchronized
    fun has(context: Context, scope: String?, id: String?): Boolean =
        scope != null && id != null && activeScope(context) == scope && file(context, scope, id).isFile

    @Synchronized
    fun save(context: Context, scope: String?, id: String?, bytes: ByteArray?): Boolean {
        return try {
        if (scope == null || id.isNullOrEmpty() || bytes == null || bytes.size > MAX_BYTES ||
            activeScope(context) != scope) return false
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return false
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 512) sample *= 2
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size,
            BitmapFactory.Options().apply { inSampleSize = sample }) ?: return false
        val output = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val rect = RectF(0f, 0f, SIZE.toFloat(), SIZE.toFloat())
        val path = Path().apply { addRoundRect(rect, 32f, 32f, Path.Direction.CW) }
        canvas.clipPath(path)
        val side = min(bitmap.width, bitmap.height)
        val x = (bitmap.width - side) / 2
        val y = (bitmap.height - side) / 2
        canvas.drawBitmap(bitmap, Rect(x, y, x + side, y + side), rect,
            Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        bitmap.recycle()
        canvas.drawRect(rect, Paint().apply {
            shader = LinearGradient(0f, 0f, 0f, SIZE.toFloat(),
                intArrayOf(0xA0000000.toInt(), 0x65000000, 0xF5000000.toInt()),
                floatArrayOf(0f, 0.38f, 1f), Shader.TileMode.CLAMP)
        })
        val out = ByteArrayOutputStream()
        output.compress(Bitmap.CompressFormat.PNG, 100, out)
        output.recycle()
        if (activeScope(context) != scope) return false
        val target = AtomicFile(file(context, scope, id))
        val stream = target.startWrite()
        try {
            stream.write(out.toByteArray())
            target.finishWrite(stream)
        } catch (e: Exception) {
            target.failWrite(stream)
            throw e
        }
        dir(context).listFiles()?.filter { it.extension == "png" }
            ?.sortedByDescending { it.lastModified() }?.drop(MAX_FILES)?.forEach { it.delete() }
        true
    } catch (_: Exception) {
        false
        }
    }

    @Synchronized
    fun art(context: Context, id: String?): ByteArray? = try {
        val scope = activeScope(context)
        if (scope == null || id == null) null else file(context, scope, id).takeIf { it.isFile }?.readBytes()
    } catch (_: Exception) { null }

    fun version(bytes: ByteArray?) = if (bytes == null) "art-v1-none" else "art-v1-" + digest(bytes)

    @Synchronized
    fun forVersion(context: Context, version: String): ByteArray? = try {
        val scope = activeScope(context)
        if (scope == null || version == "art-v1-none") null
        else dir(context).listFiles()?.asSequence()
            ?.filter { it.name.startsWith(scope + "_") && it.extension == "png" }
            ?.map { it.readBytes() }?.firstOrNull { this.version(it) == version }
    } catch (_: Exception) { null }
}
