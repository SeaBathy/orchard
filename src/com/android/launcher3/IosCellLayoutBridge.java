/*
 * Orchard: access to CellLayout's package-private reorder logic for in-place widget resizing
 * (app.lawnchair.ios.IosWidgetResize), the way AppWidgetResizeFrame uses it.
 */
package com.android.launcher3;

import android.view.View;

import com.android.launcher3.celllayout.CellLayoutLayoutParams;

/**
 * Resizes a widget in place through {@link CellLayout#createAreaForResize}: other items are pushed
 * out of the way by Launcher3's reorder algorithm, and everything that moved (the widget included)
 * is written to the database ({@code commitTempPlacement}).
 */
public final class IosCellLayoutBridge {

    private IosCellLayoutBridge() { }

    /**
     * Gives {@code widget} (a child of {@code layout}) the span {@code spanX} x {@code spanY} at
     * ({@code cellX}, {@code cellY}). Returns false, leaving everything as it was, if there is no
     * room for it on the page.
     */
    public static boolean resizeWidget(CellLayout layout, View widget, int cellX, int cellY,
            int spanX, int spanY) {
        if (!(widget.getLayoutParams() instanceof CellLayoutLayoutParams)) {
            return false;
        }
        CellLayoutLayoutParams lp = (CellLayoutLayoutParams) widget.getLayoutParams();
        int oldSpanX = lp.cellHSpan;
        int oldSpanY = lp.cellVSpan;
        // Like AppWidgetResizeFrame dragging the bottom / trailing borders.
        int[] direction = new int[] {spanX != oldSpanX ? 1 : 0, spanY != oldSpanY ? 1 : 0};

        layout.markCellsAsUnoccupiedForView(widget);
        boolean resized = false;
        try {
            // A first pass places the other items (temporarily), the second one commits it all.
            if (layout.createAreaForResize(cellX, cellY, spanX, spanY, widget, direction, false)) {
                lp.setTmpCellX(cellX);
                lp.setTmpCellY(cellY);
                lp.cellHSpan = spanX;
                lp.cellVSpan = spanY;
                resized = layout.createAreaForResize(
                        cellX, cellY, spanX, spanY, widget, direction, true);
            }
        } finally {
            if (!resized) {
                lp.cellHSpan = oldSpanX;
                lp.cellVSpan = oldSpanY;
                lp.setTmpCellX(lp.getCellX());
                lp.setTmpCellY(lp.getCellY());
                layout.revertTempState();
            }
            layout.markCellsAsOccupiedForView(widget);
            widget.requestLayout();
        }
        return resized;
    }
}
