package dev.snapswitch.tile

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
import dev.snapswitch.MainActivity
import dev.snapswitch.R

/**
 * A one-button tile that opens the app, so it's a swipe and a tap from the watch face. Snaps
 * are only listened for while the app is on screen: nothing runs in the background.
 */
class PointTileService : TileService() {

    override fun onTileRequest(requestParams: RequestBuilders.TileRequest): ListenableFuture<TileBuilders.Tile> =
        CallbackToFutureAdapter.getFuture { completer ->
            val open = ModifiersBuilders.Clickable.Builder()
                .setId("open")
                .setOnClick(
                    ActionBuilders.LaunchAction.Builder()
                        .setAndroidActivity(
                            ActionBuilders.AndroidActivity.Builder()
                                .setPackageName(packageName)
                                .setClassName(MainActivity::class.java.name)
                                .build(),
                        )
                        .build(),
                )
                .build()

            val button = LayoutElementBuilders.Box.Builder()
                .setWidth(dp(96f)).setHeight(dp(96f))
                .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
                .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
                .setModifiers(
                    ModifiersBuilders.Modifiers.Builder()
                        .setClickable(open)
                        .setBackground(
                            ModifiersBuilders.Background.Builder()
                                .setColor(argb(0xFF3A2A10.toInt()))
                                .setCorner(ModifiersBuilders.Corner.Builder().setRadius(dp(48f)).build())
                                .build(),
                        )
                        .setSemantics(ModifiersBuilders.Semantics.Builder().setContentDescription("Open Snapswitch").build())
                        .build(),
                )
                .addContent(
                    LayoutElementBuilders.Image.Builder()
                        .setResourceId(ICON)
                        .setWidth(dp(44f)).setHeight(dp(44f))
                        .setColorFilter(
                            LayoutElementBuilders.ColorFilter.Builder().setTint(argb(0xFFFFC46B.toInt())).build(),
                        )
                        .build(),
                )
                .build()

            val label = LayoutElementBuilders.Text.Builder()
                .setText("Point and snap")
                .setFontStyle(
                    LayoutElementBuilders.FontStyle.Builder()
                        .setSize(sp(14f))
                        .setColor(argb(0xFFCCCCCC.toInt()))
                        .build(),
                )
                .build()

            val root = LayoutElementBuilders.Box.Builder()
                .setWidth(expand()).setHeight(expand())
                .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
                .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
                .addContent(
                    LayoutElementBuilders.Column.Builder()
                        .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
                        .addContent(button)
                        .addContent(LayoutElementBuilders.Spacer.Builder().setHeight(dp(10f)).build())
                        .addContent(label)
                        .build(),
                )
                .build()

            completer.set(
                TileBuilders.Tile.Builder()
                    .setResourcesVersion(RESOURCES_VERSION)
                    .setTileTimeline(
                        TimelineBuilders.Timeline.Builder()
                            .addTimelineEntry(
                                TimelineBuilders.TimelineEntry.Builder()
                                    .setLayout(LayoutElementBuilders.Layout.Builder().setRoot(root).build())
                                    .build(),
                            )
                            .build(),
                    )
                    .build(),
            )
            "PointTileService.onTileRequest"
        }

    override fun onTileResourcesRequest(
        requestParams: RequestBuilders.ResourcesRequest,
    ): ListenableFuture<ResourceBuilders.Resources> = CallbackToFutureAdapter.getFuture { completer ->
        completer.set(
            ResourceBuilders.Resources.Builder()
                .setVersion(RESOURCES_VERSION)
                .addIdToImageMapping(
                    ICON,
                    ResourceBuilders.ImageResource.Builder()
                        .setAndroidResourceByResId(
                            ResourceBuilders.AndroidImageResourceByResId.Builder().setResourceId(R.drawable.ic_snap).build(),
                        )
                        .build(),
                )
                .build(),
        )
        "PointTileService.onTileResourcesRequest"
    }

    private companion object {
        const val RESOURCES_VERSION = "1"
        const val ICON = "snap"
    }
}
