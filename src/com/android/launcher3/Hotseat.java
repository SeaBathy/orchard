/*
 * Copyright (C) 2011 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * Modifications copyright 2022 Lawnchair
 */

package com.android.launcher3;

import static com.android.launcher3.LauncherAnimUtils.VIEW_TRANSLATE_X;
import static com.android.launcher3.util.MultiTranslateDelegate.INDEX_BUBBLE_ADJUSTMENT_ANIM;

import android.animation.AnimatorSet;
import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.app.WallpaperColors;
import android.app.WallpaperManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.os.Build;
import android.util.AttributeSet;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewDebug;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import androidx.core.graphics.ColorUtils;

import com.android.launcher3.taskbar.BlurredBitmapDrawable;
import com.hoko.blur.HokoBlur;
import com.patrykmichalik.opto.core.PreferenceExtensionsKt;

import app.lawnchair.DeviceProfileOverrides;
import app.lawnchair.hotseat.DisabledHotseat;
import app.lawnchair.hotseat.HotseatMode;
import app.lawnchair.hotseat.LawnchairHotseat;
import app.lawnchair.ios.glass.GlassDrawable;
import app.lawnchair.ios.glass.GlassStyle;
import app.lawnchair.ios.glass.GlassTilt;
import app.lawnchair.ios.glass.IosGlass;
import app.lawnchair.ios.wallpaper.WallpaperMaterial;
import app.lawnchair.ios.wallpaper.WallpaperMaterialDrawable;
import app.lawnchair.preferences.BasePreferenceManager;
import app.lawnchair.preferences.PreferenceManager;
import app.lawnchair.preferences2.PreferenceManager2;

import com.android.launcher3.util.HorizontalInsettableView;
import com.android.launcher3.util.MultiTranslateDelegate;
import com.android.launcher3.views.ActivityContext;
import android.graphics.drawable.Drawable;

/**
 * View class that represents the bottom row of the home screen.
 */
public class Hotseat extends CellLayout implements Insettable {

    // Ratio of empty space, qsb should take up to appear visually centered.
    public static final float QSB_CENTER_FACTOR = .325f;
    private static final int BUBBLE_BAR_ADJUSTMENT_ANIMATION_DURATION_MS = 250;

    // Dock background outside of the reference layout (landscape, multi-window, taskbar).
    private static final float DOCK_FALLBACK_INSET_DP = 14f;
    private static final float DOCK_FALLBACK_RADIUS_DP = 36f;
    // Wallpaper tint of the (white) dock material.
    private static final float DOCK_TINT_AMOUNT = 0.12f;
    private static final float DOCK_TINT_SATURATION_BOOST = 1.5f;
    private static final float DOCK_TINT_MIN_VALUE = 0.85f;
    // Liquid Glass dock: rounder corners (at least this fraction of the dock height).
    private static final float GLASS_DOCK_MIN_CORNER_FRACTION = 0.4f;

    @ViewDebug.ExportedProperty(category = "launcher")
    private boolean mHasVerticalHotseat;
    private Workspace<?> mWorkspace;
    private boolean mSendTouchToWorkspace;

    private final View mQsb;

    PreferenceManager2 preferenceManager2;
    PreferenceManager preferenceManager;

    public Hotseat(Context context) {
        this(context, null);
    }

    public Hotseat(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public Hotseat(Context context, AttributeSet attrs, int defStyle) {
        super(context, attrs, defStyle);

        preferenceManager2 = PreferenceManager2.getInstance(context);
        preferenceManager = PreferenceManager.getInstance(context);
        HotseatMode hotseatMode = PreferenceExtensionsKt.firstBlocking(preferenceManager2.getHotseatMode());
        var hotseatEnabled = PreferenceExtensionsKt.firstBlocking(preferenceManager2.isHotseatEnabled());

        if (!hotseatEnabled) {
            hotseatMode = DisabledHotseat.INSTANCE;
        }

        if (!hotseatMode.isAvailable(context)) {
            // The current hotseat mode is not available,
            // setting the hotseat mode to one that is always available
            hotseatMode = LawnchairHotseat.INSTANCE;
            PreferenceExtensionsKt.setBlocking(preferenceManager2.getHotseatMode(), hotseatMode);
        }
        int layoutId = hotseatMode.getLayoutResourceId();

        mQsb = LayoutInflater.from(context).inflate(layoutId, this, false);
        addView(mQsb);

        setUpBackground();
    }

    /**
     * Draws the reference dock: a translucent rounded rect around the hotseat icon row.
     *
     * <p>The rect comes from the {@link DeviceProfile} (reference layout: 104dp tall on a 427dp wide
     * screen, 14dp from the side and bottom edges, ~36dp corners, all scaled with the screen
     * width), so it is density independent. The four "inset" preferences, which used to be raw
     * px insets of the whole hotseat view, now only nudge that rect: each one moves its edge by
     * (value - default) px at 3x density (scaled for other densities), so at their defaults they
     * have no effect. The colour preference and the transparency preference (default 22%) still
     * apply.
     *
     * <p>When the wallpaper is one of Orchard's own (live or static), the dock shows the real the reference design
     * material: the blurred, saturated wallpaper behind it plus a light / dark tint
     * ({@link WallpaperMaterialDrawable}); the transparency preference then scales that material.
     * With any other wallpaper it falls back to a flat translucent rect whose default white is
     * tinted very slightly toward the wallpaper's primary colour.
     *
     * <p>With Liquid Glass on ({@link IosGlass}) the same rect becomes a rounder, much clearer
     * glass capsule ({@link GlassDrawable}, {@link GlassStyle#CLEAR}): the lightly blurred
     * wallpaper bent at the rim (Android 13+), a backdrop adaptive tint and the specular rim,
     * which follows device tilt while the home screen is visible.
     */
    private void setUpBackground() {
        if (!preferenceManager.getHotseatBG().get()) {
            if (getBackground() != null) setBackground(null);
            return;
        }
        DeviceProfile dp = mActivity.getDeviceProfile();
        float density = getResources().getDisplayMetrics().density;

        // Dock rect, as insets inside this view.
        Rect dock = new Rect();
        int radius;
        DeviceProfileOverrides.IosHomeLayout ios = dp.iosHomeLayout;
        if (ios != null && !dp.isVerticalBarLayout()) {
            // The hotseat view starts at the dock top: its cell row is the dock.
            dock.set(ios.dockSideInsetPx, 0, ios.dockSideInsetPx,
                    Math.max(0, dp.hotseatBarSizePx - dp.hotseatCellHeightPx));
            radius = ios.dockCornerRadiusPx;
        } else {
            // Stock layouts (landscape, multi-window, taskbar): frame the hotseat icons.
            Rect padding = dp.getHotseatLayoutPadding(getContext());
            int edge = Math.round(DOCK_FALLBACK_INSET_DP * density);
            if (dp.isVerticalBarLayout()) {
                dock.set(padding.left, padding.top, padding.right, padding.bottom);
            } else {
                dock.set(edge, padding.top, edge, padding.bottom);
            }
            radius = Math.round(DOCK_FALLBACK_RADIUS_DP * density);
        }

        // Legacy inset preferences: small adjustments relative to their defaults.
        float prefScale = density / 3f;
        dock.left = Math.max(0, dock.left + prefDelta(
                preferenceManager.getHotseatBGHorizontalInsetLeft(), prefScale));
        dock.top = Math.max(0, dock.top + prefDelta(
                preferenceManager.getHotseatBGVerticalInsetTop(), prefScale));
        dock.right = Math.max(0, dock.right + prefDelta(
                preferenceManager.getHotseatBGHorizontalInsetRight(), prefScale));
        dock.bottom = Math.max(0, dock.bottom + prefDelta(
                preferenceManager.getHotseatBGVerticalInsetBottom(), prefScale));

        var bgColor = PreferenceExtensionsKt.firstBlocking(preferenceManager2.getHotseatBackgroundColor());
        int transparency = Math.max(0, Math.min(100, preferenceManager.getHotseatBGAlpha().get()));
        int alphaValue = Math.round(transparency * 255 / 100f);
        int baseColor = bgColor.getColorPreferenceEntry().getLightColor().invoke(mContext);
        boolean defaultWhite = (baseColor & 0xFFFFFF) == 0xFFFFFF;
        int fallbackBase = defaultWhite ? tintTowardWallpaper(baseColor) : baseColor;
        int finalColor = Color.argb(alphaValue, Color.red(fallbackBase), Color.green(fallbackBase),
                Color.blue(fallbackBase));

        if (IosGlass.isEnabled(getContext())) {
            GlassDrawable glass = new GlassDrawable(getContext(), radius, GlassStyle.CLEAR, this);
            glass.setMinCornerFraction(GLASS_DOCK_MIN_CORNER_FRACTION);
            if (!defaultWhite) glass.setTintOverride(baseColor);
            glass.applyOpacityPreference(transparency,
                    preferenceManager.getHotseatBGAlpha().getDefaultValue());
            // Live tilt only on the real home screen (not in previews rendered elsewhere).
            glass.setTiltEnabled(mActivity instanceof Launcher);
            setBackground(new InsetDrawable(glass, dock.left, dock.top, dock.right, dock.bottom));
            return;
        }

        // Blurred wallpaper material when the wallpaper is ours, else the flat translucent rect
        // (radius clamped to half of the smaller side, like GradientDrawable).
        WallpaperMaterialDrawable shape = new WallpaperMaterialDrawable(this, radius, finalColor,
                defaultWhite ? null : Integer.valueOf(baseColor), transparency,
                preferenceManager.getHotseatBGAlpha().getDefaultValue());
        setBackground(new InsetDrawable(shape, dock.left, dock.top, dock.right, dock.bottom));
    }

    private static int prefDelta(BasePreferenceManager.IntPref pref, float scale) {
        return Math.round((pref.get() - pref.getDefaultValue()) * scale);
    }

    /**
     * Blends white a little toward the (saturated) primary wallpaper colour. Combined with the
     * low dock alpha this is a subtle tint, similar to the vibrancy of the reference dock material.
     */
    private int tintTowardWallpaper(int white) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O_MR1) return white;
        try {
            WallpaperColors colors = WallpaperManager.getInstance(getContext())
                    .getWallpaperColors(WallpaperManager.FLAG_SYSTEM);
            if (colors == null) return white;
            float[] hsv = new float[3];
            Color.colorToHSV(colors.getPrimaryColor().toArgb(), hsv);
            hsv[1] = Math.min(1f, hsv[1] * DOCK_TINT_SATURATION_BOOST);
            hsv[2] = Math.max(hsv[2], DOCK_TINT_MIN_VALUE);
            return ColorUtils.blendARGB(white, Color.HSVToColor(hsv), DOCK_TINT_AMOUNT);
        } catch (Exception e) {
            return white;
        }
    }

    /** A WallpaperManager.OnColorsChangedListener (API 27+) refreshing the dock tint. */
    private Object mWallpaperColorsListener;

    /** Redraws the dock when the blurred wallpaper material changes (or the wallpaper pans). */
    private final WallpaperMaterial.Listener mMaterialListener = () -> {
        Drawable background = getBackground();
        if (background != null) {
            invalidate();
        }
    };

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        WallpaperMaterial.addListener(getContext(), mMaterialListener);
        // Liquid Glass highlights only follow device tilt while the home screen is showing.
        GlassTilt.bindHomeScreen(getContext());
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1 && mWallpaperColorsListener == null) {
            WallpaperManager.OnColorsChangedListener listener = (colors, which) -> {
                if ((which & WallpaperManager.FLAG_SYSTEM) != 0) {
                    setUpBackground();
                }
            };
            try {
                WallpaperManager.getInstance(getContext())
                        .addOnColorsChangedListener(listener, getHandler());
                mWallpaperColorsListener = listener;
            } catch (Exception ignored) {
                // The tint is cosmetic.
            }
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1 && mWallpaperColorsListener != null) {
            try {
                WallpaperManager.getInstance(getContext()).removeOnColorsChangedListener(
                        (WallpaperManager.OnColorsChangedListener) mWallpaperColorsListener);
            } catch (Exception ignored) {
                // The tint is cosmetic.
            }
            mWallpaperColorsListener = null;
        }
        WallpaperMaterial.removeListener(mMaterialListener);
        GlassTilt.unbindHomeScreen(getContext());
        super.onDetachedFromWindow();
    }

    /**
     * Returns orientation specific cell X given invariant order in the hotseat
     */
    public int getCellXFromOrder(int rank) {
        return mHasVerticalHotseat ? 0 : rank;
    }

    /**
     * Returns orientation specific cell Y given invariant order in the hotseat
     */
    public int getCellYFromOrder(int rank) {
        return mHasVerticalHotseat ? (getCountY() - (rank + 1)) : 0;
    }

    boolean isHasVerticalHotseat() {
        return mHasVerticalHotseat;
    }

    public void resetLayout(boolean hasVerticalHotseat) {
        ActivityContext activityContext = ActivityContext.lookupContext(getContext());
        boolean bubbleBarEnabled = activityContext.isBubbleBarEnabled();
        boolean hasBubbles = activityContext.hasBubbles();
        removeAllViewsInLayout();
        mHasVerticalHotseat = hasVerticalHotseat;
        DeviceProfile dp = mActivity.getDeviceProfile();

        if (bubbleBarEnabled) {
            float adjustedBorderSpace = dp.getHotseatAdjustedBorderSpaceForBubbleBar(getContext());
            if (hasBubbles && Float.compare(adjustedBorderSpace, 0f) != 0) {
                getShortcutsAndWidgets().setTranslationProvider(child -> {
                    int index = getShortcutsAndWidgets().indexOfChild(child);
                    float borderSpaceDelta = adjustedBorderSpace - dp.hotseatBorderSpace;
                    return dp.iconSizePx + index * borderSpaceDelta;
                });
                if (mQsb instanceof HorizontalInsettableView) {
                    HorizontalInsettableView insettableQsb = (HorizontalInsettableView) mQsb;
                    final float insetFraction = (float) dp.iconSizePx / dp.hotseatQsbWidth;
                    // post this to the looper so that QSB has a chance to redraw itself, e.g.
                    // after device rotation
                    mQsb.post(() -> insettableQsb.setHorizontalInsets(insetFraction));
                }
            } else {
                getShortcutsAndWidgets().setTranslationProvider(null);
                if (mQsb instanceof HorizontalInsettableView) {
                    ((HorizontalInsettableView) mQsb).setHorizontalInsets(0);
                }
            }
        }

        resetCellSize(dp);
        if (hasVerticalHotseat) {
            setGridSize(1, dp.numShownHotseatIcons);
        } else {
            setGridSize(dp.numShownHotseatIcons, 1);
        }
    }

    /**
     * Adjust the hotseat icons for the bubble bar.
     *
     * <p>
     * When the bubble bar becomes visible, if needed, this method animates the
     * hotseat icons
     * to reduce the spacing between them and make room for the bubble bar. The QSB
     * width is
     * animated as well to align with the hotseat icons.
     *
     * <p>
     * When the bubble bar goes away, any adjustments that were previously made are
     * reversed.
     */
    public void adjustForBubbleBar(boolean isBubbleBarVisible) {
        DeviceProfile dp = mActivity.getDeviceProfile();
        float adjustedBorderSpace = dp.getHotseatAdjustedBorderSpaceForBubbleBar(getContext());
        if (Float.compare(adjustedBorderSpace, 0f) == 0) {
            return;
        }

        ShortcutAndWidgetContainer icons = getShortcutsAndWidgets();
        AnimatorSet animatorSet = new AnimatorSet();
        float borderSpaceDelta = adjustedBorderSpace - dp.hotseatBorderSpace;

        // update the translation provider for future layout passes of hotseat icons.
        if (isBubbleBarVisible) {
            icons.setTranslationProvider(child -> {
                int index = icons.indexOfChild(child);
                return dp.iconSizePx + index * borderSpaceDelta;
            });
        } else {
            icons.setTranslationProvider(null);
        }

        for (int i = 0; i < icons.getChildCount(); i++) {
            View child = icons.getChildAt(i);
            float tx = isBubbleBarVisible ? dp.iconSizePx + i * borderSpaceDelta : 0;
            if (child instanceof Reorderable) {
                MultiTranslateDelegate mtd = ((Reorderable) child).getTranslateDelegate();
                animatorSet.play(
                        mtd.getTranslationX(INDEX_BUBBLE_ADJUSTMENT_ANIM).animateToValue(tx));
            } else {
                animatorSet.play(ObjectAnimator.ofFloat(child, VIEW_TRANSLATE_X, tx));
            }
        }
        if (mQsb instanceof HorizontalInsettableView) {
            HorizontalInsettableView horizontalInsettableQsb = (HorizontalInsettableView) mQsb;
            ValueAnimator qsbAnimator = ValueAnimator.ofFloat(0f, 1f);
            qsbAnimator.addUpdateListener(animation -> {
                float fraction = qsbAnimator.getAnimatedFraction();
                float insetFraction = isBubbleBarVisible
                        ? (float) dp.iconSizePx * fraction / dp.hotseatQsbWidth
                        : (float) dp.iconSizePx * (1 - fraction) / dp.hotseatQsbWidth;
                horizontalInsettableQsb.setHorizontalInsets(insetFraction);
            });
            animatorSet.play(qsbAnimator);
        }
        animatorSet.setDuration(BUBBLE_BAR_ADJUSTMENT_ANIMATION_DURATION_MS).start();
    }

    @Override
    public void setInsets(Rect insets) {
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) getLayoutParams();
        DeviceProfile grid = mActivity.getDeviceProfile();

        if (grid.isVerticalBarLayout()) {
            mQsb.setVisibility(View.GONE);
            lp.height = ViewGroup.LayoutParams.MATCH_PARENT;
            if (grid.isSeascape()) {
                lp.gravity = Gravity.LEFT;
                lp.width = grid.hotseatBarSizePx + insets.left;
            } else {
                lp.gravity = Gravity.RIGHT;
                lp.width = grid.hotseatBarSizePx + insets.right;
            }
        } else {
            mQsb.setVisibility(View.VISIBLE);
            lp.gravity = Gravity.BOTTOM;
            lp.width = ViewGroup.LayoutParams.MATCH_PARENT;
            lp.height = grid.hotseatBarSizePx;
            lp.topMargin = grid.hotseatBarBottomSpacePx;
        }

        Rect padding = grid.getHotseatLayoutPadding(getContext());
        setPadding(padding.left, padding.top, padding.right, padding.bottom);
        setLayoutParams(lp);
        // The dock rect depends on the (possibly new) device profile.
        setUpBackground();
        InsettableFrameLayout.dispatchInsets(this, insets);
    }

    public void setWorkspace(Workspace<?> w) {
        mWorkspace = w;
        setCellLayoutContainer(w);
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent ev) {
        // We allow horizontal workspace scrolling from within the Hotseat. We do this
        // by delegating
        // touch intercept the Workspace, and if it intercepts, delegating touch to the
        // Workspace
        // for the remainder of the this input stream.
        int yThreshold = getMeasuredHeight() - getPaddingBottom();
        if (mWorkspace != null && ev.getY() <= yThreshold) {
            mSendTouchToWorkspace = mWorkspace.onInterceptTouchEvent(ev);
            return mSendTouchToWorkspace;
        }
        return false;
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        // See comment in #onInterceptTouchEvent
        if (mSendTouchToWorkspace) {
            final int action = event.getAction();
            switch (action & MotionEvent.ACTION_MASK) {
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    mSendTouchToWorkspace = false;
            }
            return mWorkspace.onTouchEvent(event);
        }
        // Always let touch follow through to Workspace.
        return false;
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec);

        DeviceProfile dp = mActivity.getDeviceProfile();

        int width = getShortcutsAndWidgets().getMeasuredWidth();
        mQsb.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(dp.hotseatQsbHeight, MeasureSpec.EXACTLY));
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        super.onLayout(changed, l, t, r, b);

        int qsbMeasuredWidth = mQsb.getMeasuredWidth();
        int left;
        DeviceProfile dp = mActivity.getDeviceProfile();
        if (dp.isQsbInline) {
            int qsbSpace = dp.hotseatBorderSpace;
            left = Utilities.isRtl(getResources()) ? r - getPaddingRight() + qsbSpace
                    : l + getPaddingLeft() - qsbMeasuredWidth - qsbSpace;
        } else {
            left = (r - l - qsbMeasuredWidth) / 2;
        }
        int right = left + qsbMeasuredWidth;

        int bottom = b - t - dp.getQsbOffsetY();
        int top = bottom - dp.hotseatQsbHeight;
        mQsb.layout(left, top, right, bottom);
    }

    /**
     * Sets the alpha value of just our ShortcutAndWidgetContainer.
     */
    public void setIconsAlpha(float alpha) {
        getShortcutsAndWidgets().setAlpha(alpha);
    }

    /**
     * Sets the alpha value of just our QSB.
     */
    public void setQsbAlpha(float alpha) {
        mQsb.setAlpha(alpha);
    }

    public float getIconsAlpha() {
        return getShortcutsAndWidgets().getAlpha();
    }

    /**
     * Returns the QSB inside hotseat
     */
    public View getQsb() {
        return mQsb;
    }

}
