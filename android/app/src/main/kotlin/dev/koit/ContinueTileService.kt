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
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import androidx.wear.tiles.TileService
import com.google.common.util.concurrent.ListenableFuture
import kotlin.concurrent.thread

/** The playing book, else the latest from the cached shelf; a tap opens its player. */
class ContinueTileService : TileService() {

    override fun onTileRequest(
        requestParams: RequestBuilders.TileRequest,
    ): ListenableFuture<TileBuilders.Tile> = CallbackToFutureAdapter.getFuture { completer ->
        // Off the main thread: reads a file.
        thread {
            try {
                val playing = ContinueTile.playing
                val book = playing ?: ContinueTile.cachedBook(this)
                val device = requestParams.deviceConfiguration
                val shortest = minOf(device.screenWidthDp, device.screenHeightDp)
                val size = if (shortest > 0) (shortest * 0.80f).coerceIn(120f, 184f) else 152f
                completer.set(tile(book, playing != null, size, TileArtwork.art(this, book?.id)))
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
            TileArtwork.forVersion(this, version)?.let { bytes ->
                resources.addIdToImageMapping("cover", ResourceBuilders.ImageResource.Builder()
                    .setInlineResource(ResourceBuilders.InlineImageResource.Builder()
                        .setData(bytes).setWidthPx(192).setHeightPx(192).build())
                    .build())
            }
            completer.set(resources.build())
        }
        "ContinueTileService.onTileResourcesRequest"
    }

    private fun tile(book: ContinueTile.Book?, playing: Boolean, size: Float, art: ByteArray?): TileBuilders.Tile {
        val column = LayoutElementBuilders.Column.Builder()
            .setWidth(dp(size - 26f))
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
        if (book == null) {
            column.addContent(text(applicationInfo.loadLabel(packageManager).toString(), 16f, WHITE, 2))
        } else {
            val heading = if (playing) R.string.now_playing else R.string.continue_listening
            column.addContent(text(getString(heading), 11f, GREY, 1))
                .addContent(spacer(9f))
                .addContent(text(book.title, 16f, WHITE, 2))
            if (book.author.isNotEmpty()) {
                column.addContent(spacer(3f)).addContent(text(book.author, 11f, GREY, 1))
            }
        }
        // This is an open-player affordance, not a fake background play/pause toggle.
        column.addContent(spacer(9f)).addContent(
            LayoutElementBuilders.Box.Builder()
                .setWidth(dp(44f)).setHeight(dp(44f))
                .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
                .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
                .setModifiers(ModifiersBuilders.Modifiers.Builder()
                    .setBackground(background(0xFFE4EAFF.toInt(), 22f)).build())
                .addContent(text("›", 29f, 0xFF131A27.toInt(), 1)).build(),
        )
        val card = LayoutElementBuilders.Box.Builder()
            .setWidth(dp(size)).setHeight(dp(size))
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .setModifiers(ModifiersBuilders.Modifiers.Builder()
                .setBackground(background(0xFF21242C.toInt(), size / 6))
                .setClickable(ModifiersBuilders.Clickable.Builder()
                    .setId("open").setOnClick(open(book)).build()).build())
        if (art != null) {
            card.addContent(LayoutElementBuilders.Image.Builder()
                .setResourceId("cover").setWidth(dp(size)).setHeight(dp(size)).build())
        }
        card.addContent(column.build())
        val root = LayoutElementBuilders.Box.Builder()
            .setWidth(expand()).setHeight(expand())
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .addContent(card.build()).build()
        return TileBuilders.Tile.Builder()
            .setResourcesVersion(TileArtwork.version(art))
            .setTileTimeline(TimelineBuilders.Timeline.fromLayoutElement(root))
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
