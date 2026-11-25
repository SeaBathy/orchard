package com.android.launcher3.folder;

import static com.android.launcher3.icons.IconNormalizer.ICON_VISIBLE_AREA_FACTOR;

/**
 * Lays out the items of a folder icon preview.
 *
 * Orchard: the preview is a fixed 3x3 grid of mini icons filled in reading order. The mini
 * icons always have the same size, regardless of how many items the folder contains.
 */
public class ClippedFolderIconLayoutRule {

    public static final int PREVIEW_GRID_COLUMNS = 3;
    public static final int PREVIEW_GRID_ROWS = 3;
    public static final int MAX_NUM_ITEMS_IN_PREVIEW = PREVIEW_GRID_COLUMNS * PREVIEW_GRID_ROWS;

    // Outer padding and gap between mini icons, as fractions of the preview (background) size.
    // The reference design: for a 65dp folder, ~14dp mini icons with ~4.5dp gaps and ~7.5dp inset.
    private static final float GRID_PADDING_FRACTION = 0.115f;
    private static final float GRID_GAP_FRACTION = 0.065f;

    private static final float MAX_RADIUS_DILATION = 0.25f;
    // The max amount of overlap the preview items can go outside of the background bounds.
    public static final float ICON_OVERLAP_FACTOR = 1 + (MAX_RADIUS_DILATION / 2f);

    public static final int EXIT_INDEX = -2;
    public static final int ENTER_INDEX = -3;

    private float[] mTmpPoint = new float[2];

    private float mAvailableSpace;
    private float mIconSize;
    private boolean mIsRtl;
    private float mPadding;
    private float mGap;
    private float mCellSize;
    // Size at which an icon drawable is drawn so that its visible shape fills a grid cell.
    private float mDrawnIconSize;

    public void init(int availableSpace, float intrinsicIconSize, boolean rtl) {
        init(availableSpace, intrinsicIconSize, rtl, ICON_VISIBLE_AREA_FACTOR);
    }

    /**
     * @param iconVisibleFactor fraction of an icon drawable covered by its visible shape. Icon
     *                          drawables carry transparent padding, so they are drawn slightly
     *                          larger than their grid cell.
     */
    public void init(int availableSpace, float intrinsicIconSize, boolean rtl,
            float iconVisibleFactor) {
        mAvailableSpace = availableSpace;
        mIconSize = intrinsicIconSize;
        mIsRtl = rtl;
        mPadding = availableSpace * GRID_PADDING_FRACTION;
        mGap = availableSpace * GRID_GAP_FRACTION;
        mCellSize = (availableSpace - 2 * mPadding - (PREVIEW_GRID_COLUMNS - 1) * mGap)
                / PREVIEW_GRID_COLUMNS;
        float visibleFactor = iconVisibleFactor > 0 ? iconVisibleFactor : ICON_VISIBLE_AREA_FACTOR;
        mDrawnIconSize = mCellSize / visibleFactor;
    }

    public PreviewItemDrawingParams computePreviewItemDrawingParams(int index, int curNumItems,
            PreviewItemDrawingParams params) {
        float totalScale = scaleForItem(curNumItems);
        float transX;
        float transY;

        if (index == EXIT_INDEX) {
            // Items leaving the preview slide out past the end of the first row.
            getGridPosition(0, PREVIEW_GRID_COLUMNS, mTmpPoint);
        } else if (index == ENTER_INDEX) {
            // Items entering the preview slide in from past the end of the last row.
            getGridPosition(PREVIEW_GRID_ROWS - 1, PREVIEW_GRID_COLUMNS, mTmpPoint);
        } else if (index >= MAX_NUM_ITEMS_IN_PREVIEW) {
            // Items beyond those displayed in the preview are animated to the center
            mTmpPoint[0] = mTmpPoint[1] = mAvailableSpace / 2 - (mIconSize * totalScale) / 2;
        } else {
            getPosition(index, mTmpPoint);
        }

        transX = mTmpPoint[0];
        transY = mTmpPoint[1];

        if (params == null) {
            params = new PreviewItemDrawingParams(transX, transY, totalScale);
        } else {
            params.update(transX, transY, totalScale);
        }
        return params;
    }

    /**
     * Returns the top-left of the icon drawable placed in the given cell of the 3x3 grid. The
     * column may be outside of the grid (used for the enter / exit positions).
     */
    private void getGridPosition(int row, int col, float[] result) {
        int visualCol = mIsRtl ? (PREVIEW_GRID_COLUMNS - 1 - col) : col;
        float centerX = mPadding + mCellSize / 2f + visualCol * (mCellSize + mGap);
        float centerY = mPadding + mCellSize / 2f + row * (mCellSize + mGap);
        result[0] = centerX - mDrawnIconSize / 2f;
        result[1] = centerY - mDrawnIconSize / 2f;
    }

    private void getPosition(int index, float[] result) {
        // Reading order: fill the first row, then the next one.
        getGridPosition(index / PREVIEW_GRID_COLUMNS, index % PREVIEW_GRID_COLUMNS, result);
    }

    public float scaleForItem(int numItems) {
        // Mini icons have the same size regardless of the number of items in the preview.
        return mIconSize > 0 ? mDrawnIconSize / mIconSize : 0;
    }

    public float getIconSize() {
        return mIconSize;
    }
}
