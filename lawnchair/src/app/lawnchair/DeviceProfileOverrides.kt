package app.lawnchair

import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.util.DisplayMetrics
import android.util.TypedValue
import androidx.core.content.res.ResourcesCompat
import app.lawnchair.icons.CustomAdaptiveIconDrawable
import app.lawnchair.ios.IosAppLibrary
import app.lawnchair.preferences.PreferenceManager
import app.lawnchair.preferences2.PreferenceManager2
import app.lawnchair.preferences2.firstBlocking
import com.android.launcher3.InvariantDeviceProfile
import com.android.launcher3.InvariantDeviceProfile.INDEX_DEFAULT
import com.android.launcher3.InvariantDeviceProfile.INDEX_LANDSCAPE
import com.android.launcher3.InvariantDeviceProfile.INDEX_TWO_PANEL_LANDSCAPE
import com.android.launcher3.InvariantDeviceProfile.INDEX_TWO_PANEL_PORTRAIT
import com.android.launcher3.R
import com.android.launcher3.icons.IconNormalizer
import com.android.launcher3.util.MainThreadInitializedObject
import com.android.launcher3.util.SafeCloseable
import com.patrykmichalik.opto.core.firstBlocking
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class DeviceProfileOverrides(context: Context) : SafeCloseable {
    private val prefs = PreferenceManager.getInstance(context)
    private val preferenceManager2 = PreferenceManager2.getInstance(context)

    private val predefinedGrids = InvariantDeviceProfile.parseAllGridOptions(context)
        .map { option ->
            val gridInfo = DBGridInfo(
                numHotseatColumns = option.numHotseatIcons,
                numRows = option.numRows,
                numColumns = option.numColumns,
            )
            gridInfo to option.name
        }

    fun getGridInfo() = DBGridInfo(prefs)

    fun getGridInfo(gridName: String) = predefinedGrids
        .first { it.second == gridName }
        .first

    fun getGridName(gridInfo: DBGridInfo): String {
        val match = predefinedGrids
            .firstOrNull { it.first.numRows >= gridInfo.numRows && it.first.numColumns >= gridInfo.numColumns }
            ?: predefinedGrids.last()
        return match.second
    }

    fun getCurrentGridName() = getGridName(getGridInfo())

    fun setCurrentGrid(gridName: String) {
        val gridInfo = getGridInfo(gridName)
        prefs.workspaceRows.set(gridInfo.numRows)
        prefs.workspaceColumns.set(gridInfo.numColumns)
        prefs.hotseatColumns.set(gridInfo.numHotseatColumns)
    }

    fun getOverrides(defaultGrid: InvariantDeviceProfile.GridOption) = Options(
        prefs = prefs,
        prefs2 = preferenceManager2,
        defaultGrid = defaultGrid,
    )

    fun getTextFactors() = TextFactors(preferenceManager2)
    override fun close() {
        TODO("Not yet implemented")
    }

    data class DBGridInfo(
        val numHotseatColumns: Int,
        val numRows: Int,
        val numColumns: Int,
    ) {
        val dbFile get() = "launcher_${numRows}_${numColumns}_$numHotseatColumns.db"

        constructor(prefs: PreferenceManager) : this(
            numHotseatColumns = prefs.hotseatColumns.get(),
            numRows = prefs.workspaceRows.get(),
            numColumns = prefs.workspaceColumns.get(),
        )
    }

    data class Options(
        val numAllAppsColumns: Int,
        val numFolderRows: Int,
        val numFolderColumns: Int,

        val iconSizeFactor: Float,
        val allAppsIconSizeFactor: Float,

        val enableTaskbarOnPhone: Boolean,
    ) {
        constructor(
            prefs: PreferenceManager,
            prefs2: PreferenceManager2,
            defaultGrid: InvariantDeviceProfile.GridOption,
        ) : this(
            // The App Library always uses a 4 column grid.
            numAllAppsColumns = if (prefs.iosAppLibrary.get()) {
                IosAppLibrary.NUM_COLUMNS
            } else {
                prefs2.drawerColumns.firstBlocking(gridOption = defaultGrid)
            },
            numFolderRows = prefs.folderRows.get(defaultGrid),
            numFolderColumns = prefs2.folderColumns.firstBlocking(gridOption = defaultGrid),

            iconSizeFactor = prefs2.homeIconSizeFactor.firstBlocking(),
            allAppsIconSizeFactor = prefs2.drawerIconSizeFactor.firstBlocking(),

            enableTaskbarOnPhone = prefs2.enableTaskbarOnPhone.firstBlocking(),
        )

        fun applyUi(idp: InvariantDeviceProfile) {
            // apply grid size
            idp.numAllAppsColumns = numAllAppsColumns
            idp.numDatabaseAllAppsColumns = numAllAppsColumns
            idp.numFolderRows[INDEX_DEFAULT] = numFolderRows
            idp.numFolderColumns[INDEX_DEFAULT] = numFolderColumns

            // apply icon and text size
            idp.iconSize[INDEX_DEFAULT] *= iconSizeFactor
            idp.iconSize[INDEX_LANDSCAPE] *= iconSizeFactor
            idp.iconSize[INDEX_TWO_PANEL_PORTRAIT] *= iconSizeFactor
            idp.iconSize[INDEX_TWO_PANEL_LANDSCAPE] *= iconSizeFactor

            idp.allAppsIconSize[INDEX_DEFAULT] *= allAppsIconSizeFactor
            idp.allAppsIconSize[INDEX_LANDSCAPE] *= allAppsIconSizeFactor
            idp.allAppsIconSize[INDEX_TWO_PANEL_PORTRAIT] *= allAppsIconSizeFactor
            idp.allAppsIconSize[INDEX_TWO_PANEL_LANDSCAPE] *= allAppsIconSizeFactor
        }
    }

    data class TextFactors(
        val iconTextSizeFactor: Float,
        val allAppsIconTextSizeFactor: Float,
        val iconFolderTextSizeFactor: Float,
    ) {
        constructor(
            prefs2: PreferenceManager2,
        ) : this(
            enableIconText = prefs2.showIconLabelsOnHomeScreen.firstBlocking(),
            iconTextSizeFactor = prefs2.homeIconLabelSizeFactor.firstBlocking(),
            enableIconTextFolder = prefs2.showIconLabelsOnHomeScreenFolder.firstBlocking(),
            iconFolderTextSizeFactor = prefs2.homeIconLabelFolderSizeFactor.firstBlocking(),
            enableAllAppsIconText = prefs2.showIconLabelsInDrawer.firstBlocking(),
            allAppsIconTextSizeFactor = prefs2.drawerIconLabelSizeFactor.firstBlocking(),
        )

        constructor(
            enableIconText: Boolean,
            iconTextSizeFactor: Float,
            enableIconTextFolder: Boolean,
            iconFolderTextSizeFactor: Float,
            enableAllAppsIconText: Boolean,
            allAppsIconTextSizeFactor: Float,
        ) : this(
            iconTextSizeFactor = if (enableIconText) iconTextSizeFactor else 0f,
            allAppsIconTextSizeFactor = if (enableAllAppsIconText) allAppsIconTextSizeFactor else 0f,
            iconFolderTextSizeFactor = if (enableIconTextFolder) iconFolderTextSizeFactor else 0f,
        )
    }

    /**
     * The reference home screen geometry for phones in portrait, consumed by
     * [com.android.launcher3.DeviceProfile] (workspace grid, labels, hotseat/dock),
     * [com.android.launcher3.Hotseat] (dock background) and [app.lawnchair.ios.IosSearchPillIndicator].
     *
     * Every length is specified in reference points measured on a 393 x 852 pt reference screen and
     * converted with [ptPx] = portrait screen width / 393, so every phone gets the same
     * proportions (on a 427 dp wide screen 1 pt = 1.086 dp). Vertically the grid is anchored to the
     * top of the screen and the dock/search pill to the bottom; extra height ends up between the
     * last icon row and the search pill, like on taller screens. Short screens (or more than six
     * rows) compress the vertical rhythm uniformly so nothing overlaps.
     *
     * All values are in px. [workspacePadding] uses Launcher3's convention (relative to the
     * system insets, see `DeviceProfile.workspacePadding`); CellLayouts get no extra padding.
     */
    class IosHomeLayout private constructor(
        /** px per reference point. */
        @JvmField val ptPx: Float,
        /** Icon drawable size (the bitmap incl. its transparent normalization margin). */
        @JvmField val iconSizePx: Int,
        /** Visible (masked) icon size, ~60 pt. */
        @JvmField val iconVisibleSizePx: Int,
        /** Workspace label text size (already includes the label size preference, 0 if hidden). */
        @JvmField val iconTextSizePx: Int,
        /**
         * Gap between the icon drawable and the label line box. Usually negative: the icon bitmap
         * has a transparent margin below the visible icon and Inter has a tall line box.
         */
        @JvmField val iconDrawablePaddingPx: Int,
        /** Column pitch (cell width). */
        @JvmField val cellWidthPx: Int,
        /** Row pitch (cell height). */
        @JvmField val cellHeightPx: Int,
        /** Offset of the icon drawable (bitmap) top inside its cell, used as cellYPaddingPx. */
        @JvmField val iconTopInCellPx: Int,
        @JvmField val workspacePadding: Rect,
        /** Insets of widgets inside their cells: reference widgets top-align with icons, 2x2 = 158 pt. */
        @JvmField val widgetPadding: Rect,
        /** Dock (hotseat background) height, the hotseat icons are centered in it. */
        @JvmField val dockHeightPx: Int,
        /** Dock distance from the left/right screen edges. */
        @JvmField val dockSideInsetPx: Int,
        /** Dock distance from the bottom screen edge. */
        @JvmField val dockBottomMarginPx: Int,
        @JvmField val dockCornerRadiusPx: Int,
        /** Search pill size, text size, glyph size and its distance above the dock top. */
        @JvmField val pillWidthPx: Int,
        @JvmField val pillHeightPx: Int,
        @JvmField val pillGapAboveDockPx: Int,
        @JvmField val pillTextSizePx: Float,
        @JvmField val pillGlyphSizePx: Float,
    ) {

        override fun toString(): String = "IosHomeLayout(ptPx=$ptPx, icon=$iconSizePx/$iconVisibleSizePx, " +
            "text=$iconTextSizePx, drawablePadding=$iconDrawablePaddingPx, cell=${cellWidthPx}x$cellHeightPx, " +
            "iconTopInCell=$iconTopInCellPx, workspacePadding=$workspacePadding, widgetPadding=$widgetPadding, " +
            "dock=h$dockHeightPx side$dockSideInsetPx bottom$dockBottomMarginPx r$dockCornerRadiusPx, " +
            "pill=${pillWidthPx}x$pillHeightPx gap$pillGapAboveDockPx text$pillTextSizePx)"

        companion object {
            /** Reference screen width, in points. */
            private const val REFERENCE_WIDTH_PT = 393f

            private const val ICON_PT = 60f

            /** Screen edge to the first column's visible icon edge. */
            private const val ICON_SIDE_INSET_PT = 31.3f

            /** Smallest column pitch relative to the icon before icons shrink (5+ columns). */
            private const val MIN_PITCH_TO_ICON = 1.3f
            private const val ROW_PITCH_PT = 98f

            /** Screen top to the first row's visible icon top. */
            private const val FIRST_ICON_TOP_PT = 84.7f

            /** Cell top to the visible icon top (also the widget top inset). */
            private const val ICON_TOP_IN_CELL_PT = 17f
            private const val LABEL_TEXT_PT = 11.5f

            /** Visible icon bottom to the label baseline (cap top is ~8 pt below the icon). */
            private const val LABEL_BASELINE_PT = 16.6f
            private const val WIDGET_SMALL_PT = 158f
            private const val DOCK_HEIGHT_PT = 95.7f
            private const val DOCK_INSET_PT = 12.9f
            private const val DOCK_RADIUS_PT = 33.1f

            /** Minimum dock space around an (enlarged) icon. */
            private const val DOCK_MIN_ICON_MARGIN_PT = 8f
            private const val PILL_WIDTH_PT = 76.4f
            private const val PILL_HEIGHT_PT = 29.45f
            private const val PILL_GAP_PT = 18.4f
            private const val PILL_TEXT_PT = 12f
            private const val PILL_GLYPH_PT = 11f

            /** Minimum gap between the last row's cells and the search pill. */
            private const val CELLS_TO_PILL_MIN_GAP_PT = 4f

            /**
             * The first row's visible icon top stays at least this far below the status bar, which
             * keeps it clear of the edit mode "+" / "Done" buttons (6 dp margin + 30 dp + 8 dp).
             */
            private const val MIN_ICON_TOP_BELOW_STATUS_BAR_DP = 44f

            /** How far the dock may reach into the gesture navigation inset. */
            private const val DOCK_OVER_GESTURE_INSET_DP = 10f

            /**
             * Inter (the label font) line box top above the baseline, in em: head.yMax 3072 / 2816
             * units per em. TextView puts the first baseline this far below the line top
             * (includeFontPadding).
             */
            private const val LABEL_FONT_TOP_EM = 3072f / 2816f

            /** Inter line box bottom below the baseline, in em: head.yMin -900 / 2816. */
            private const val LABEL_FONT_BOTTOM_EM = 900f / 2816f

            /** Labels never shrink below this when a short screen compresses the rows. */
            private const val MIN_LABEL_SCALE = 0.85f

            /** Visible fraction of an icon bitmap for the default "cupertino" mask. */
            private const val DEFAULT_ICON_VISIBLE_FRACTION = 0.8265f

            /** The reference design "Large" icons: icon size relative to the regular ("Small") one. */
            private const val LARGE_ICON_FACTOR = 1.15f

            private var cachedMaskId: String? = null
            private var cachedVisibleFraction = DEFAULT_ICON_VISIBLE_FRACTION

            /**
             * Whether the reference design "Large" icons are on ([PreferenceManager.iosLargeIcons]): bigger
             * home screen and dock icons without labels. Labels in the App Library and in folders
             * stay.
             */
            @JvmStatic
            fun isLargeIcons(context: Context): Boolean =
                runCatching { PreferenceManager.getInstance(context).iosLargeIcons.get() }.getOrDefault(false)

            /**
             * Fraction of the icon bitmap covered by the visible (masked) icon for the current
             * icon shape: [IconNormalizer] shrinks adaptive icons so their area matches a
             * reference, e.g. 0.8265 for the cupertino squircle, 0.91 for a circle.
             */
            @JvmStatic
            @Synchronized
            fun iconVisibleFraction(): Float {
                val maskId = CustomAdaptiveIconDrawable.sMaskId
                if (maskId != null && maskId == cachedMaskId) return cachedVisibleFraction
                val fraction = runCatching {
                    val drawable = CustomAdaptiveIconDrawable(
                        ColorDrawable(Color.BLACK),
                        ColorDrawable(Color.BLACK),
                    )
                    IconNormalizer.normalizeAdaptiveIcon(drawable, 200, null)
                }.getOrNull()
                cachedVisibleFraction = if (fraction != null && fraction in 0.6f..1f) {
                    fraction
                } else {
                    DEFAULT_ICON_VISIBLE_FRACTION
                }
                cachedMaskId = maskId
                return cachedVisibleFraction
            }

            /**
             * @param labelSizeFactor the home label size preference (0 when labels are hidden),
             *        relative to its default.
             */
            @JvmStatic
            fun create(
                context: Context,
                metrics: DisplayMetrics,
                widthPx: Int,
                heightPx: Int,
                insets: Rect,
                numColumns: Int,
                numRows: Int,
                isGestureMode: Boolean,
                labelSizeFactor: Float,
            ): IosHomeLayout {
                val res = context.resources
                val prefs2 = PreferenceManager2.getInstance(context)
                val density = metrics.density
                val pt = min(widthPx, heightPx) / REFERENCE_WIDTH_PT
                val cols = max(1, numColumns)
                val rows = max(1, numRows)

                // User preferences act relative to their defaults (so the defaults give reference sizes).
                // The reference design "Large" icons: bigger icons, no labels, same grid (icons grow around
                // their center, see below).
                val largeIcons = isLargeIcons(context)
                val defaultIconFactor = runCatching {
                    ResourcesCompat.getFloat(res, R.dimen.config_default_home_icon_size_factor)
                }.getOrDefault(1f)
                val iconFactor = (prefs2.homeIconSizeFactor.firstBlocking() / defaultIconFactor)
                    .coerceIn(0.5f, 1.5f) * (if (largeIcons) LARGE_ICON_FACTOR else 1f)
                val defaultLabelFactor = runCatching {
                    ResourcesCompat.getFloat(res, R.dimen.config_default_home_icon_label_size_factor)
                }.getOrDefault(1f)
                val labelFactor = if (largeIcons) 0f else (labelSizeFactor / defaultLabelFactor).coerceIn(0f, 2f)
                val bottomFactor = prefs2.hotseatBottomFactor.firstBlocking().coerceIn(0f, 3f)

                // ---- Columns ----
                val sideInset = ICON_SIDE_INSET_PT * pt
                var refIcon = ICON_PT * pt
                var pitchX = if (cols > 1) (widthPx - 2 * sideInset - refIcon) / (cols - 1) else widthPx - 2 * sideInset
                if (cols > 1 && pitchX < refIcon * MIN_PITCH_TO_ICON) {
                    // More than 4 columns: shrink the icons so they keep some air between them.
                    refIcon = (widthPx - 2 * sideInset) / (1 + MIN_PITCH_TO_ICON * (cols - 1))
                    pitchX = refIcon * MIN_PITCH_TO_ICON
                }
                val hScale = refIcon / (ICON_PT * pt)
                val cellWidth = pitchX.roundToInt()

                // ---- Dock + search pill (anchored to the bottom) ----
                val dockInset = DOCK_INSET_PT * pt
                val dockBottomF = if (isGestureMode) {
                    // Sit low like the reference design: the dock may cover the top of the gesture area.
                    max(dockInset * bottomFactor, insets.bottom - DOCK_OVER_GESTURE_INSET_DP * density)
                } else {
                    // 3-button navigation: stay above the buttons.
                    insets.bottom + dockInset * 0.5f * bottomFactor
                }
                val dockBottom = dockBottomF.roundToInt()
                val pillHeight = (PILL_HEIGHT_PT * pt).roundToInt()
                val pillGap = (PILL_GAP_PT * pt).roundToInt()

                // ---- Rows (anchored to the top) ----
                val iconTop0 = ICON_TOP_IN_CELL_PT * pt
                val rowPitch0 = ROW_PITCH_PT * pt
                val minFirstIconTop = insets.top + MIN_ICON_TOP_BELOW_STATUS_BAR_DP * density
                var firstIconTop = max(FIRST_ICON_TOP_PT * pt, minFirstIconTop)
                // The pill top uses the reference dock height (only enlarged icons grow the dock).
                val refDockHeight = DOCK_HEIGHT_PT * pt
                val pillTop = heightPx - dockBottom - refDockHeight - pillGap - pillHeight
                val bottomLimit = pillTop - CELLS_TO_PILL_MIN_GAP_PT * pt
                val gridSpan = rows * rowPitch0 - iconTop0 // first icon top -> last cell bottom
                if (firstIconTop + gridSpan > bottomLimit) {
                    // Short screen: first pull the grid up (never above the status bar clearance),
                    // then compress the vertical rhythm.
                    firstIconTop = max(minFirstIconTop, bottomLimit - gridSpan)
                }
                val vScale = if (firstIconTop + gridSpan > bottomLimit) {
                    ((bottomLimit - firstIconTop) / gridSpan).coerceIn(0.6f, 1f)
                } else {
                    1f
                }
                val rowPitch = (rowPitch0 * vScale).roundToInt()
                val contentScale = min(hScale, vScale)

                // ---- Label ----
                // sp, so the system font scale still applies; the baseline offset scales with it.
                // Labels shrink less than icons on short screens to stay readable.
                val labelScale = min(hScale, max(vScale, MIN_LABEL_SCALE))
                val labelSp = LABEL_TEXT_PT * pt * labelScale / density
                val textSize = (TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, labelSp, metrics) * labelFactor)
                    .roundToInt()
                // Visible icon bottom to the bottom of the label's line box.
                val labelBlock = textSize * (LABEL_BASELINE_PT / LABEL_TEXT_PT + LABEL_FONT_BOTTOM_EM)

                // ---- Icon ----
                val visibleFraction = iconVisibleFraction()
                val baseVisible = ICON_PT * pt * contentScale
                // Icon top inside the cell: 17 pt, less if a large (font scaled / compressed)
                // label would not fit in the row otherwise.
                val iconTopInCell = min(iconTop0 * vScale, rowPitch - baseVisible - labelBlock).coerceAtLeast(0f)
                val visibleTarget = min(baseVisible * iconFactor, min(cellWidth.toFloat(), rowPitch * 0.8f))
                val iconSize = max(1, (visibleTarget / visibleFraction).roundToInt())
                val iconVisible = iconSize * visibleFraction
                val bitmapMargin = (iconSize - iconVisible) / 2f
                // Enlarged icons grow around their center, so the grid rhythm stays the same.
                val visibleTop = max(0f, iconTopInCell - (iconVisible - baseVisible) / 2f)
                val cellYPadding = max(0, (visibleTop - bitmapMargin).roundToInt())

                val drawablePadding = if (textSize > 0) {
                    val baselineBelowIcon = textSize * (LABEL_BASELINE_PT / LABEL_TEXT_PT)
                    (baselineBelowIcon - bitmapMargin - textSize * LABEL_FONT_TOP_EM).roundToInt()
                } else {
                    0
                }

                // ---- Workspace padding ----
                val containerWidth = cols * cellWidth
                val left = (widthPx - containerWidth) / 2
                val right = widthPx - containerWidth - left
                val cellsTop = max(insets.top, (firstIconTop - iconTopInCell).roundToInt())
                val cellsBottom = cellsTop + rows * rowPitch
                val workspacePadding = Rect(
                    max(0, left - insets.left),
                    cellsTop - insets.top,
                    max(0, right - insets.right),
                    max(0, heightPx - insets.bottom - cellsBottom),
                )

                // ---- Widgets: 2x2 = 158 pt square, top-aligned with the icons of its first row ----
                val widgetSize = WIDGET_SMALL_PT * pt * contentScale
                val widgetH = max(0, ((2 * cellWidth - widgetSize) / 2f).roundToInt())
                val widgetTop = iconTopInCell.roundToInt()
                val widgetBottom = max(0, (2 * rowPitch - widgetSize).roundToInt() - widgetTop)
                val widgetPadding = Rect(widgetH, widgetTop, widgetH, widgetBottom)

                // ---- Dock ----
                val dockHeight = max(refDockHeight, iconVisible + 2 * DOCK_MIN_ICON_MARGIN_PT * pt).roundToInt()

                // ---- Search pill ----
                val pillTextSize = TypedValue.applyDimension(
                    TypedValue.COMPLEX_UNIT_SP,
                    PILL_TEXT_PT * pt / density,
                    metrics,
                )

                return IosHomeLayout(
                    ptPx = pt,
                    iconSizePx = iconSize,
                    iconVisibleSizePx = iconVisible.roundToInt(),
                    iconTextSizePx = textSize,
                    iconDrawablePaddingPx = drawablePadding,
                    cellWidthPx = cellWidth,
                    cellHeightPx = rowPitch,
                    iconTopInCellPx = cellYPadding,
                    workspacePadding = workspacePadding,
                    widgetPadding = widgetPadding,
                    dockHeightPx = dockHeight,
                    dockSideInsetPx = dockInset.roundToInt(),
                    dockBottomMarginPx = max(0, dockBottom),
                    dockCornerRadiusPx = (DOCK_RADIUS_PT * pt).roundToInt(),
                    pillWidthPx = (PILL_WIDTH_PT * pt).roundToInt(),
                    pillHeightPx = pillHeight,
                    pillGapAboveDockPx = pillGap,
                    pillTextSizePx = pillTextSize,
                    pillGlyphSizePx = PILL_GLYPH_PT * pt,
                )
            }
        }
    }

    companion object {
        @JvmField
        val INSTANCE = MainThreadInitializedObject(::DeviceProfileOverrides)
    }
}
