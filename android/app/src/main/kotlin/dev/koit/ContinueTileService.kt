package dev.koit.abs_wear

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import java.io.ByteArrayOutputStream
import androidx.concurrent.futures.CallbackToFutureAdapter
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ColorBuilders.argb
import androidx.wear.protolayout.DimensionBuilders.dp
import androidx.wear.protolayout.DimensionBuilders.expand
import androidx.wear.protolayout.DimensionBuilders.sp
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.TimelineBuilders
import androidx.wear.protolayout.ProtoLayoutScope
import androidx.wear.protolayout.modifiers.clickable
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import androidx.wear.tiles.TileService
import com.google.common.util.concurrent.ListenableFuture
import kotlin.concurrent.thread

/** Continue listening: direct controls and a separate tap-to-open title. */
class ContinueTileService : TileService() {

    override fun onTileRequest(
        requestParams: RequestBuilders.TileRequest,
    ): ListenableFuture<TileBuilders.Tile> = CallbackToFutureAdapter.getFuture { completer ->
        // Off the main thread: reads a file.
        thread {
            try {
                TileControlService.fallback(this, requestParams.currentState.lastClickableId)
                val book = ContinueTile.selected(this)
                val current = ContinueTile.playback?.takeIf { it.book == book }
                val playing = current?.playing == true
                val device = requestParams.deviceConfiguration
                val width = device.screenWidthDp.takeIf { it > 0 }?.toFloat() ?: 192f
                val height = device.screenHeightDp.takeIf { it > 0 }?.toFloat() ?: 192f
                completer.set(tile(requestParams.scope, book, playing, width, height,
                    TileArtwork.art(this, book?.id), ContinueTile.progress(this, book), current?.sleepMinutes, current?.chapter))
            } catch (e: Exception) {
                completer.setException(e)
            }
        }
        "ContinueTileService.onTileRequest"
    }

    override fun onTileResourcesRequest(
        requestParams: RequestBuilders.ResourcesRequest,
    ): ListenableFuture<ResourceBuilders.Resources> = CallbackToFutureAdapter.getFuture { completer ->
        thread {
            val version = requestParams.version
            val resources = ResourceBuilders.Resources.Builder().setVersion(version)
            val parts = version.split("-", limit = 3)
            val percent = parts.getOrNull(1)?.toIntOrNull()?.coerceIn(0, 100) ?: 0
            val ring = renderRing(percent)
            resources.addIdToImageMapping("ring", ResourceBuilders.ImageResource.Builder()
                .setInlineResource(ResourceBuilders.InlineImageResource.Builder().setData(ring).build()).build())
            TileArtwork.forVersion(this, parts.getOrNull(2) ?: "")?.let { TileArtwork.pixels(it) }?.let { bytes ->
                resources.addIdToImageMapping("cover", ResourceBuilders.ImageResource.Builder()
                    .setInlineResource(ResourceBuilders.InlineImageResource.Builder()
                        .setWidthPx(TileArtwork.WIDTH).setHeightPx(TileArtwork.HEIGHT)
                        .setFormat(ResourceBuilders.IMAGE_FORMAT_RGB_565)
                        .setData(bytes).build())
                    .build())
            }
            mapOf(
                "play" to R.drawable.tile_play, "pause" to R.drawable.tile_pause,
                "previous" to R.drawable.tile_previous, "next" to R.drawable.tile_next,
                "volume_down" to R.drawable.tile_volume_down,
                "volume_up" to R.drawable.tile_volume_up,
                "sleep" to R.drawable.tile_sleep,
            ).forEach { (id, drawable) ->
                resources.addIdToImageMapping(id, ResourceBuilders.ImageResource.Builder()
                    .setAndroidResourceByResId(ResourceBuilders.AndroidImageResourceByResId.Builder()
                        .setResourceId(drawable).build()).build())
            }
            completer.set(resources.build())
        }
        "ContinueTileService.onTileResourcesRequest"
    }

    private fun tile(scope: ProtoLayoutScope, book: ContinueTile.Book?, playing: Boolean,
                     width: Float, height: Float, art: ByteArray?, progress: Float?,
                     sleepMinutes: Int?, chapter: String?): TileBuilders.Tile {
        // A wide capsule on the circular display, rather than a rounded square.
        // Keep brand text separate and the larger controls within the safe chord.
        val shortest = minOf(width, height)
        val cardWidth = shortest * 0.955f
        val cardHeight = shortest * 0.69f
        val column = LayoutElementBuilders.Column.Builder()
            .setWidth(dp(cardWidth - 14f))
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
        val shelf = ContinueTile.shelf(this)
        val hasBook = book != null && shelf != null
        if (book == null || shelf == null) {
            column.addContent(text(getString(R.string.continue_listening), 16f, WHITE, 2))
            column.addContent(spacer(8f)).addContent(text("›", 28f, WHITE, 1))
            column.setModifiers(ModifiersBuilders.Modifiers.Builder()
                .setClickable(ModifiersBuilders.Clickable.Builder()
                    .setId("open").setOnClick(open(null)).build()).build())
        } else {
            val meta = LayoutElementBuilders.Column.Builder()
                .setWidth(dp(cardWidth - 36f))
                .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
                .setModifiers(ModifiersBuilders.Modifiers.Builder()
                    .setClickable(ModifiersBuilders.Clickable.Builder()
                        .setId("open_book").setOnClick(open(book)).build()).build())
                .addContent(text(book.title, 14f, WHITE, 1))
            val detail = chapter?.takeIf { it.isNotBlank() } ?: book.author
            val hint = if (resources.configuration.locales[0].language == "zh") "换书" else "Books"
            val subtitle = if (playing) detail else "$hint · $detail"
            if (subtitle.isNotEmpty()) {
                meta.addContent(text(subtitle, 10f, GREY, 1))
            }
            column.addContent(meta.build())
            column.addContent(spacer(shortest * 0.02f))
            val side = shortest * 0.202f
            val middle = shortest * 0.24f
            val controls = LayoutElementBuilders.Row.Builder()
                .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
                .addContent(control(scope, shelf, book, "previous", side, false, books = !playing))
                .addContent(LayoutElementBuilders.Spacer.Builder().setWidth(dp(shortest * 0.042f)).build())
                .addContent(control(scope, shelf, book, if (playing) "pause" else "play", middle, true, progress = progress))
                .addContent(LayoutElementBuilders.Spacer.Builder().setWidth(dp(shortest * 0.042f)).build())
                .addContent(control(scope, shelf, book, "next", side, false, books = !playing))
            column.addContent(controls.build())
            column.addContent(spacer(shortest * 0.012f))
            val small = shortest * 0.175f
            val utilities = LayoutElementBuilders.Row.Builder()
                .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
                .addContent(control(scope, shelf, book, "volume_down", small, false))
                .addContent(LayoutElementBuilders.Spacer.Builder().setWidth(dp(shortest * 0.008f)).build())
                .addContent(control(scope, shelf, book, "sleep", small, false, sleepMinutes))
                .addContent(LayoutElementBuilders.Spacer.Builder().setWidth(dp(shortest * 0.008f)).build())
                .addContent(control(scope, shelf, book, "volume_up", small, false))
            column.addContent(utilities.build())
        }
        val capsule = LayoutElementBuilders.Box.Builder()
            .setWidth(dp(cardWidth)).setHeight(dp(cardHeight))
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .setModifiers(ModifiersBuilders.Modifiers.Builder()
                .setBackground(background(0xFF25262A.toInt(), cardHeight / 2f)).build())
        if (art != null && hasBook) {
            capsule.addContent(LayoutElementBuilders.Image.Builder()
                .setResourceId("cover").setWidth(dp(cardWidth)).setHeight(dp(cardHeight))
                .setContentScaleMode(LayoutElementBuilders.CONTENT_SCALE_MODE_FIT).build())
        }
        capsule.addContent(column.build())
        // Position the brand independently; the capsule remains exactly at
        // the display midpoint (equal top/bottom and left/right margins).
        val headerTop = (((height - cardHeight) / 2f - 16f) / 2f).coerceAtLeast(2f)
        val header = LayoutElementBuilders.Box.Builder()
            .setWidth(expand()).setHeight(expand())
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_TOP)
            .setModifiers(ModifiersBuilders.Modifiers.Builder()
                .setPadding(ModifiersBuilders.Padding.Builder().setTop(dp(headerTop)).build())
                .build())
            .addContent(text(TileControlService.volume(this)?.let { "ABS · $it%" } ?: "ABS", 10f, WHITE, 1)).build()
        val root = LayoutElementBuilders.Box.Builder()
            .setWidth(expand()).setHeight(expand())
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .addContent(header)
            .addContent(capsule.build())
        return TileBuilders.Tile.Builder()
            .setResourcesVersion("v9-" + ((progress ?: 0f) * 100).toInt().coerceIn(0, 100) + "-" + TileArtwork.version(art))
            .setTileTimeline(TimelineBuilders.Timeline.fromLayoutElement(root.build()))
            .build()
    }

    private fun control(scope: ProtoLayoutScope, shelf: String, book: ContinueTile.Book,
                        command: String, size: Float, primary: Boolean,
                        sleepMinutes: Int? = null, progress: Float? = null, books: Boolean = false): LayoutElementBuilders.Box {
        val id = TileControlService.clickId(shelf, book, command)
        val action = scope.clickable(
            pendingIntent = TileControlService.pendingIntent(this, id),
            id = id,
            fallbackAction = ActionBuilders.LoadAction.Builder().build(),
            minClickableWidth = size, minClickableHeight = size,
        )
        val zh = resources.configuration.locales[0].language == "zh"
        val label = when (command) {
            "play" -> if (zh) "播放" else "Play"
            "pause" -> if (zh) "暂停" else "Pause"
            "previous" -> if (books) (if (zh) "上一本" else "Previous book") else if (zh) "上一章" else "Previous chapter"
            "next" -> if (books) (if (zh) "下一本" else "Next book") else if (zh) "下一章" else "Next chapter"
            "volume_down" -> if (zh) "音量减" else "Volume down"
            "volume_up" -> if (zh) "音量加" else "Volume up"
            else -> if (zh) "睡眠定时" else "Sleep timer"
        }
        val mods = ModifiersBuilders.Modifiers.Builder()
            .setClickable(action)
            .setSemantics(ModifiersBuilders.Semantics.Builder().setContentDescription(if (primary && progress != null) "$label ${(progress * 100).toInt()}%" else label).build())
        val activeTimer = command == "sleep" && sleepMinutes != null
        val transport = primary || command == "previous" || command == "next"
        if (transport || activeTimer) mods.setBackground(background(
            if (activeTimer) WHITE else 0xB011141A.toInt(), size / 2))
        val box = LayoutElementBuilders.Box.Builder()
            .setWidth(dp(size)).setHeight(dp(size))
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .setModifiers(mods.build())
        if (primary) {
            box.addContent(LayoutElementBuilders.Image.Builder().setResourceId("ring")
                .setWidth(dp(size)).setHeight(dp(size)).build())
        }
        if (activeTimer) {
            box.addContent(text(if (zh) "${sleepMinutes}分" else "${sleepMinutes}m",
                12f, 0xFF131A27.toInt(), 1))
        } else {
            val iconSize = if (primary) size * 0.53f else if (transport) size * 0.45f else size * 0.52f
            box.addContent(LayoutElementBuilders.Image.Builder().setResourceId(command)
                .setWidth(dp(iconSize)).setHeight(dp(iconSize)).build())
        }
        return box.build()
    }

    /** A transparent resource; progress is keyed in the resource version. */
    private fun renderRing(percent: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 8f
            strokeCap = Paint.Cap.ROUND
            color = 0x45FFFFFF
        }
        val bounds = RectF(10f, 10f, 118f, 118f)
        canvas.drawOval(bounds, paint)
        if (percent > 0) {
            paint.color = WHITE
            canvas.drawArc(bounds, -90f, 360f * percent / 100f, false, paint)
        }
        val bytes = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes)
        bitmap.recycle()
        return bytes.toByteArray()
    }

    private fun background(color: Int, radius: Float) = ModifiersBuilders.Background.Builder()
        .setColor(argb(color))
        .setCorner(ModifiersBuilders.Corner.Builder().setRadius(dp(radius)).build())
        .build()

    private fun open(book: ContinueTile.Book?): ActionBuilders.LaunchAction {
        val activity = ActionBuilders.AndroidActivity.Builder()
            .setPackageName(packageName)
            .setClassName(MainActivity::class.java.name)
        if (book != null) {
            activity.addKeyToExtraMapping(ContinueTile.EXTRA_ITEM, stringExtra(book.id))
            book.episodeId?.let { activity.addKeyToExtraMapping(ContinueTile.EXTRA_EPISODE, stringExtra(it)) }
        }
        return ActionBuilders.LaunchAction.Builder().setAndroidActivity(activity.build()).build()
    }

    private fun stringExtra(value: String) = ActionBuilders.AndroidStringExtra.Builder().setValue(value).build()

    private fun spacer(height: Float) = LayoutElementBuilders.Spacer.Builder().setHeight(dp(height)).build()

    private fun text(value: String, size: Float, color: Int, maxLines: Int) =
        LayoutElementBuilders.Text.Builder()
            .setText(value)
            .setMaxLines(maxLines)
            .setMultilineAlignment(LayoutElementBuilders.TEXT_ALIGN_CENTER)
            .setOverflow(LayoutElementBuilders.TEXT_OVERFLOW_ELLIPSIZE_END)
            .setFontStyle(
                LayoutElementBuilders.FontStyle.Builder()
                    .setSize(sp(size))
                    .setColor(argb(color))
                    .build(),
            )
            .build()

    private companion object {
        const val WHITE = 0xFFFFFFFF.toInt()
        const val GREY = 0xFFE0E3EA.toInt()
    }
}
