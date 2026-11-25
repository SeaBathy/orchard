/*
 * Copyright (C) 2026 Lawnchair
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
 */
package com.android.launcher3.util;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.view.animation.AnimationUtils;

import androidx.annotation.NonNull;

/**
 * Orchard "rubber band" overscroll, instead of Android's stretch (12+) or glow: the content is
 * moved past the edge with diminishing returns while pulled, and springs back when released.
 * When a fling hits the edge, the content bounces past it and springs back.
 *
 * <p>This effect draws nothing ({@link #draw(Canvas)} returns false): the host reads the offset
 * with {@link #getOffset(int)} while drawing and translates its content by it, away from the edge.
 *
 * <p>Pull distances are fractions of the host size, like for any {@link android.widget.EdgeEffect}.
 * A pull of x px on a host of size d px shows as an offset of {@code d * (1 - 1 / (0.55 * x / d + 1))}
 * (UIScrollView's rubber band). The spring back is critically damped with a ~0.4s response.
 */
public class RubberBandEdgeEffect extends EdgeEffectCompat {

    /** UIScrollView's rubber band coefficient. */
    private static final float RUBBER_BAND_COEFFICIENT = 0.55f;

    /** Response of the spring back, in seconds (critically damped). */
    private static final float SPRING_RESPONSE = 0.4f;
    private static final float OMEGA = (float) (2 * Math.PI / SPRING_RESPONSE);

    /** Share of a fling's velocity that goes into the bounce when it hits the edge. */
    private static final float ABSORB_VELOCITY_FACTOR = 0.35f;
    /** The furthest a fling can bounce past the edge, as a fraction of the host size. */
    private static final float MAX_ABSORB_OFFSET = 0.08f;

    /** A pull can't go beyond the full size of the host. */
    private static final float MAX_PULL_DISTANCE = 1f;
    /** Offsets below this (in px) once moving back count as settled. */
    private static final float REST_OFFSET = 0.5f;

    private static final int STATE_IDLE = 0;
    private static final int STATE_PULL = 1;
    private static final int STATE_SPRING = 2;

    private final Runnable mInvalidate;

    private int mState = STATE_IDLE;
    /** Size of the host along the overscroll direction, in px. */
    private int mSize;
    /** While pulled: the (undamped) pull distance, as a fraction of {@link #mSize}. */
    private float mPullDistance;
    /** While springing: offset (px) and velocity (px/s, away from the edge) at mSpringStartTime. */
    private float mSpringStartOffset;
    private float mSpringStartVelocity;
    private long mSpringStartTime;

    /**
     * @param invalidateOnAnimation called when the host needs to draw again (e.g.
     *                              {@code View::postInvalidateOnAnimation})
     */
    public RubberBandEdgeEffect(Context context, @NonNull Runnable invalidateOnAnimation) {
        super(context);
        mInvalidate = invalidateOnAnimation;
    }

    /**
     * Returns the offset (px, >= 0) the host should currently move its content by, away from this
     * edge, and keeps the spring back going. {@code size} is the size of the host along the
     * overscroll direction.
     */
    public float getOffset(int size) {
        if (size > 0) {
            mSize = size;
        }
        switch (mState) {
            case STATE_PULL:
                return rubberBand(mPullDistance * mSize, mSize);
            case STATE_SPRING: {
                float offset = updateSpring();
                if (mState != STATE_IDLE) {
                    mInvalidate.run();
                }
                return offset;
            }
            default:
                return 0;
        }
    }

    /** Size of the host along the overscroll direction (the second value, as for any edge). */
    @Override
    public void setSize(int width, int height) {
        if (height > 0) {
            mSize = height;
        }
    }

    @Override
    public boolean isFinished() {
        if (mState == STATE_SPRING) {
            // Settles even if the host isn't drawn anymore.
            updateSpring();
        }
        return mState == STATE_IDLE;
    }

    @Override
    public void finish() {
        mState = STATE_IDLE;
        mPullDistance = 0;
        mSpringStartOffset = 0;
        mSpringStartVelocity = 0;
    }

    @Override
    public float getDistance() {
        return currentPullDistance();
    }

    @Override
    public void onPull(float deltaDistance) {
        onPull(deltaDistance, 0.5f);
    }

    @Override
    public void onPull(float deltaDistance, float displacement) {
        onPullDistance(deltaDistance, displacement);
    }

    @Override
    public float onPullDistance(float deltaDistance, float displacement) {
        if (!ValueAnimator.areAnimatorsEnabled()) {
            finish();
            return 0f;
        }
        // Catches the content where it is if it is springing back.
        float current = currentPullDistance();
        float pulled = Math.min(MAX_PULL_DISTANCE, Math.max(0f, current + deltaDistance));
        float consumed = pulled - current;
        if (pulled == 0f) {
            finish();
            return consumed;
        }
        mPullDistance = pulled;
        mState = STATE_PULL;
        mInvalidate.run();
        return consumed;
    }

    @Override
    public void onRelease() {
        if (mState != STATE_PULL) {
            return;
        }
        startSpring(rubberBand(mPullDistance * mSize, mSize), 0f);
    }

    @Override
    public void onAbsorb(int velocity) {
        if (!ValueAnimator.areAnimatorsEnabled()) {
            finish();
            return;
        }
        float offset = mState == STATE_IDLE ? 0f : getOffset(0);
        float v = Math.abs(velocity) * ABSORB_VELOCITY_FACTOR;
        if (mSize > 0) {
            // A critically damped spring starting at 0 with velocity v peaks at v / (omega * e).
            v = Math.min(v, MAX_ABSORB_OFFSET * mSize * OMEGA * (float) Math.E);
        }
        startSpring(offset, v);
    }

    @Override
    public boolean draw(Canvas canvas) {
        // The host translates its content (see getOffset); nothing to draw.
        return false;
    }

    @Override
    public int getMaxHeight() {
        return 0;
    }

    private void startSpring(float offset, float velocity) {
        mSpringStartOffset = offset;
        mSpringStartVelocity = velocity;
        mSpringStartTime = AnimationUtils.currentAnimationTimeMillis();
        mPullDistance = 0;
        mState = STATE_SPRING;
        mInvalidate.run();
    }

    /**
     * Returns the current offset of the spring back (closed form, so it can be called any number
     * of times per frame), and ends it once settled.
     */
    private float updateSpring() {
        float t = (AnimationUtils.currentAnimationTimeMillis() - mSpringStartTime) / 1000f;
        // x(t) = (A + B t) e^(-w t), x'(t) = (v0 - w B t) e^(-w t), A = x0, B = v0 + w x0.
        float a = mSpringStartOffset;
        float b = mSpringStartVelocity + OMEGA * a;
        float decay = (float) Math.exp(-OMEGA * t);
        float offset = (a + b * t) * decay;
        float velocity = (mSpringStartVelocity - OMEGA * b * t) * decay;
        if (offset < 0f || (offset < REST_OFFSET && velocity <= 0f)) {
            finish();
            return 0f;
        }
        return offset;
    }

    /** The pull distance (fraction of the size) matching what is shown right now. */
    private float currentPullDistance() {
        switch (mState) {
            case STATE_PULL:
                return mPullDistance;
            case STATE_SPRING: {
                if (mSize <= 0) {
                    return 0f;
                }
                float offset = updateSpring();
                return mState == STATE_IDLE ? 0f : inverseRubberBand(offset, mSize) / mSize;
            }
            default:
                return 0f;
        }
    }

    /** Offset shown for a pull of {@code x} px on a host of size {@code d} px. */
    private static float rubberBand(float x, float d) {
        if (d <= 0) {
            return 0;
        }
        return d * (1 - 1 / (RUBBER_BAND_COEFFICIENT * x / d + 1));
    }

    /** Pull (px) that shows as {@code offset} px on a host of size {@code d} px. */
    private static float inverseRubberBand(float offset, float d) {
        float ratio = Math.min(offset / d, 0.95f);
        return offset / (RUBBER_BAND_COEFFICIENT * (1 - ratio));
    }
}
