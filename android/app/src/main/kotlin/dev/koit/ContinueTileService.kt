package dev.koit.abs_wear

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
                val playing = book != null && ContinueTile.playback?.let {
                    it.book == book && it.playing
                } == true
                val device = requestParams.deviceConfiguration
                val width = device.screenWidthDp.takeIf { it > 0 }?.toFloat() ?: 192f
                val height = device.screenHeightDp.takeIf { it > 0 }?.toFloat() ?: 192f
                completer.set(tile(requestParams.scope, book, playing, width, height,
                    TileArtwork.art(this, book?.id)))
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
            TileArtwork.forVersion(this, version.removePrefix("v4-"))?.let { bytes ->
                resources.addIdToImageMapping("cover", ResourceBuilders.ImageResource.Builder()
                    .setInlineResource(ResourceBuilders.InlineImageResource.Builder()
                        .setData(bytes).build())
                    .build())
            }
            mapOf(
                "play" to R.drawable.tile_play, "pause" to R.drawable.tile_pause,
                "previous" to R.drawable.tile_previous, "next" to R.drawable.tile_next,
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
                     width: Float, height: Float, art: ByteArray?): TileBuilders.Tile {
        // A wide capsule on the circular display, rather than a rounded square.
        // Keep brand text separate and the larger controls within the safe chord.
        val shortest = minOf(width, height)
        val cardWidth = shortest * 0.92f
        val cardHeight = shortest * 0.70f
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
                .addContent(text(book.title, 17f, WHITE, 2))
            if (book.author.isNotEmpty()) {
                meta.addContent(spacer(3f)).addContent(text(book.author, 12f, GREY, 1))
            }
            column.addContent(meta.build())
            column.addContent(spacer(11f))
            val side = (shortest * 0.218f).coerceIn(36f, 50f)
            val middle = (shortest * 0.25f).coerceIn(44f, 58f)
            val controls = LayoutElementBuilders.Row.Builder()
                .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
                .addContent(control(scope, shelf, book, "previous", side, false))
                .addContent(LayoutElementBuilders.Spacer.Builder().setWidth(dp(5f)).build())
                .addContent(control(scope, shelf, book, if (playing) "pause" else "play", middle, true))
                .addContent(LayoutElementBuilders.Spacer.Builder().setWidth(dp(5f)).build())
                .addContent(control(scope, shelf, book, "next", side, false))
            column.addContent(controls.build())
        }
        val capsule = LayoutElementBuilders.Box.Builder()
            .setWidth(dp(cardWidth)).setHeight(dp(cardHeight))
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .setModifiers(ModifiersBuilders.Modifiers.Builder()
                .setBackground(background(0xFF252934.toInt(), cardHeight / 2f)).build())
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
            .addContent(text("ABS", 10f, GREY, 1)).build()
        val root = LayoutElementBuilders.Box.Builder()
            .setWidth(expand()).setHeight(expand())
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .addContent(header)
            .addContent(capsule.build())
        return TileBuilders.Tile.Builder()
            .setResourcesVersion("v4-" + TileArtwork.version(art))
            .setTileTimeline(TimelineBuilders.Timeline.fromLayoutElement(root.build()))
            .build()
    }

    private fun control(scope: ProtoLayoutScope, shelf: String, book: ContinueTile.Book,
                        command: String, size: Float, primary: Boolean): LayoutElementBuilders.Box {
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
            "previous" -> if (zh) "上一章" else "Previous chapter"
            else -> if (zh) "下一章" else "Next chapter"
        }
        val mods = ModifiersBuilders.Modifiers.Builder()
            .setClickable(action)
            .setSemantics(ModifiersBuilders.Semantics.Builder().setContentDescription(label).build())
        mods.setBackground(background(
            if (primary) 0xFFE4EAFF.toInt() else 0x990E131B.toInt(), size / 2))
        return LayoutElementBuilders.Box.Builder()
            .setWidth(dp(size)).setHeight(dp(size))
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .setModifiers(mods.build())
            .addContent(LayoutElementBuilders.Image.Builder()
                .setResourceId(command).setWidth(dp(if (primary) 29f else 24f))
                .setHeight(dp(if (primary) 29f else 24f)).build())
            .build()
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
