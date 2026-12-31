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

/** Small persisted thumbnails, scoped to the signed-in account. No network or tokens in the tile. */
internal object TileArtwork {
    const val WIDTH = 256
    const val HEIGHT = 185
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
        File(dir(context), scope + "_capsule9_" + digest(id.toByteArray()) + ".png")

    private fun previousFile(context: Context, scope: String, id: String) =
        File(dir(context), scope + "_oval_" + digest(id.toByteArray()) + ".png")

    private fun legacyFile(context: Context, scope: String, id: String) =
        File(dir(context), scope + "_" + digest(id.toByteArray()) + ".png")

    @Synchronized
    fun has(context: Context, scope: String?, id: String?): Boolean =
        scope != null && id != null && activeScope(context) == scope && file(context, scope, id).isFile

    @Synchronized
    fun save(context: Context, scope: String?, id: String?, bytes: ByteArray?): Boolean {
        return try {
        if (scope == null || id.isNullOrEmpty() || bytes == null || bytes.size > MAX_BYTES ||
            activeScope(context) != scope) return false
        val out = render(bytes, shade = true) ?: return false
        if (activeScope(context) != scope) return false
        val target = AtomicFile(file(context, scope, id))
        val stream = target.startWrite()
        try {
            stream.write(out)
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

    private fun render(bytes: ByteArray, shade: Boolean): ByteArray? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 640) sample *= 2
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size,
            BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        val output = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        canvas.drawColor(android.graphics.Color.BLACK)
        val rect = RectF(0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat())
        val radius = HEIGHT / 2f
        canvas.clipPath(Path().apply { addRoundRect(rect, radius, radius, Path.Direction.CW) })
        val ratio = WIDTH.toFloat() / HEIGHT
        val sourceWidth = minOf(bitmap.width, (bitmap.height * ratio).toInt()).coerceAtLeast(1)
        val sourceHeight = minOf(bitmap.height, (bitmap.width / ratio).toInt()).coerceAtLeast(1)
        val x = (bitmap.width - sourceWidth) / 2
        val y = (bitmap.height - sourceHeight) / 2
        canvas.drawBitmap(bitmap, Rect(x, y, x + sourceWidth, y + sourceHeight), rect,
            Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        bitmap.recycle()
        if (shade) canvas.drawRect(rect, Paint().apply {
            shader = LinearGradient(0f, 0f, 0f, HEIGHT.toFloat(),
                intArrayOf(0x66000000, 0x71000000, 0x99000000.toInt()),
                floatArrayOf(0f, 0.48f, 1f), Shader.TileMode.CLAMP)
        })
        val out = ByteArrayOutputStream()
        output.compress(Bitmap.CompressFormat.PNG, 100, out)
        output.recycle()
        return out.toByteArray()
    }

    @Synchronized
    fun art(context: Context, id: String?): ByteArray? = try {
        val scope = activeScope(context)
        if (scope == null || id == null) null else
            file(context, scope, id).takeIf { it.isFile }?.readBytes()
                ?: File(dir(context), scope + "_capsule8_" + digest(id.toByteArray()) + ".png").takeIf { it.isFile }?.let { render(it.readBytes(), shade = false) }
                ?: File(dir(context), scope + "_capsule7_" + digest(id.toByteArray()) + ".png").takeIf { it.isFile }?.let { render(it.readBytes(), shade = false) }
                ?: previousFile(context, scope, id).takeIf { it.isFile }?.let { render(it.readBytes(), shade = false) }
                ?: legacyFile(context, scope, id).takeIf { it.isFile }?.let { render(it.readBytes(), shade = false) }
    } catch (_: Exception) { null }

    fun pixels(bytes: ByteArray): ByteArray? {
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
        val bitmap = decoded.copy(Bitmap.Config.RGB_565, false) ?: return null
        val buffer = java.nio.ByteBuffer.allocate(bitmap.byteCount)
        bitmap.copyPixelsToBuffer(buffer)
        bitmap.recycle()
        decoded.recycle()
        return buffer.array()
    }

    fun version(bytes: ByteArray?) = if (bytes == null) "art-v9-none" else "art-v9-" + digest(bytes)

    @Synchronized
    fun forVersion(context: Context, version: String): ByteArray? = try {
        val scope = activeScope(context)
        if (scope == null || version == "art-v9-none") null
        else dir(context).listFiles()?.asSequence()
            ?.filter { it.name.startsWith(scope + "_") && it.extension == "png" }
            ?.mapNotNull { if (it.name.contains("_capsule9_")) it.readBytes() else render(it.readBytes(), shade = false) }
            ?.firstOrNull { this.version(it) == version }
    } catch (_: Exception) { null }
}
