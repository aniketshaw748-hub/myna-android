/*
 * Copyright (C) 2014 The Android Open Source Project
 * modified
 * SPDX-License-Identifier: Apache-2.0 AND GPL-3.0-only
 */

package helium314.keyboard.keyboard.internal;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;

import helium314.keyboard.keyboard.Key;
import helium314.keyboard.latin.R;
import helium314.keyboard.latin.common.ColorType;
import helium314.keyboard.latin.common.Colors;
import helium314.keyboard.latin.common.CoordinateUtils;
import helium314.keyboard.latin.settings.Settings;
import helium314.keyboard.latin.utils.ViewLayoutUtils;

import java.util.ArrayDeque;
import java.util.HashMap;

/**
 * This class controls pop up key previews. This class decides:
 * - what kind of key previews should be shown.
 * - where key previews should be placed.
 * - how key previews should be shown and dismissed.
 */
public final class KeyPreviewChoreographer {
    // Free {@link KeyPreviewView} pool that can be used for key preview.
    private final ArrayDeque<KeyPreviewView> mFreeKeyPreviewViews = new ArrayDeque<>();
    // Map from {@link Key} to {@link KeyPreviewView} that is currently being displayed as key
    // preview.
    private final HashMap<Key,KeyPreviewView> mShowingKeyPreviewViews = new HashMap<>();

    private final KeyPreviewDrawParams mParams;

    public KeyPreviewChoreographer(final KeyPreviewDrawParams params) {
        mParams = params;
    }

    public KeyPreviewView getKeyPreviewView(final Key key, final ViewGroup placerView) {
        KeyPreviewView keyPreviewView = mShowingKeyPreviewViews.remove(key);
        if (keyPreviewView != null) {
            return keyPreviewView;
        }
        keyPreviewView = mFreeKeyPreviewViews.poll();
        if (keyPreviewView != null) {
            return keyPreviewView;
        }
        final Context context = placerView.getContext();
        keyPreviewView = new KeyPreviewView(context, null /* attrs */);
        keyPreviewView.setBackgroundResource(mParams.mPreviewBackgroundResId);
        if (isBubble()) // Myna: the bubble floats a little above the keys
            keyPreviewView.setElevation(BUBBLE_ELEVATION_DP * context.getResources().getDisplayMetrics().density);
        placerView.addView(keyPreviewView, ViewLayoutUtils.newLayoutParam(placerView, 0, 0));
        return keyPreviewView;
    }

    public boolean isShowingKeyPreview(final Key key) {
        return mShowingKeyPreviewViews.containsKey(key);
    }

    public void dismissKeyPreview(final Key key) {
        if (key == null) {
            return;
        }
        final KeyPreviewView keyPreviewView = mShowingKeyPreviewViews.get(key);
        if (keyPreviewView == null) {
            return;
        }
        // Dismiss preview
        mShowingKeyPreviewViews.remove(key);
        keyPreviewView.animate().cancel(); // Myna: the pop may still be running
        keyPreviewView.setScaleX(1f);
        keyPreviewView.setScaleY(1f);
        keyPreviewView.setTag(null);
        keyPreviewView.setVisibility(View.INVISIBLE);
        mFreeKeyPreviewViews.add(keyPreviewView);
    }

    public void placeAndShowKeyPreview(final Key key, final KeyboardIconsSet iconsSet,
            final KeyDrawParams drawParams, final int fullKeyboardViewWidth, final int[] keyboardOrigin,
            final ViewGroup placerView) {
        final KeyPreviewView keyPreviewView = getKeyPreviewView(key, placerView);
        placeKeyPreview(key, keyPreviewView, iconsSet, drawParams, fullKeyboardViewWidth, keyboardOrigin);
        showKeyPreview(key, keyPreviewView);
    }

    private void placeKeyPreview(Key key, KeyPreviewView keyPreviewView, KeyboardIconsSet iconsSet,
            KeyDrawParams drawParams, int fullKeyboardViewWidth, int[] originCoords) {
        keyPreviewView.setPreviewVisual(key, iconsSet, drawParams);
        final boolean bubble = isBubble();
        int keyDrawWidth = key.getDrawWidth();
        if (bubble) {
            // Myna: Gboard's bubble: a little wider and taller than the key, just above it, in the key's colour (was a
            // tall slab rising from the key's bottom edge, coloured like the background)
            keyPreviewView.measure(
                    View.MeasureSpec.makeMeasureSpec(Math.round(keyDrawWidth * BUBBLE_WIDTH), View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(Math.round(key.getHeight() * BUBBLE_HEIGHT), View.MeasureSpec.EXACTLY));
        } else {
            keyPreviewView.measure(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        mParams.setGeometry(keyPreviewView);
        final int bubbleGap = bubble
                ? Math.round(BUBBLE_GAP_DP * keyPreviewView.getResources().getDisplayMetrics().density) : 0;
        // Myna: a long-press panel opens where the bubble was (MainKeyboardView aligns it to this offset)
        if (bubble) mParams.setVisibleOffset(-bubbleGap);
        int previewWidth = keyPreviewView.getMeasuredWidth();
        int previewHeight = keyPreviewView.getMeasuredHeight();
        int originX = CoordinateUtils.x(originCoords);
        // The key preview is horizontally aligned with the center of the visible part of the
        // parent key. If it doesn't fit in this {@link KeyboardView}, it is moved inward to fit and
        // the left/right background is used if such background is specified.
        int keyPreviewPosition;
        int previewX = key.getDrawX() - (previewWidth - keyDrawWidth) / 2 + originX;
        if (previewX < originX) {
            previewX = originX;
            keyPreviewPosition = KeyPreviewView.POSITION_LEFT;
        } else if (previewX > fullKeyboardViewWidth - previewWidth + originX) {
            previewX = fullKeyboardViewWidth - previewWidth + originX;
            keyPreviewPosition = KeyPreviewView.POSITION_RIGHT;
        } else {
            keyPreviewPosition = KeyPreviewView.POSITION_MIDDLE;
        }
        boolean hasPopupKeys = (key.getPopupKeys() != null);
        keyPreviewView.setPreviewBackground(hasPopupKeys, keyPreviewPosition);
        Colors colors = Settings.getValues().mColors;
        colors.setBackground(keyPreviewView, ColorType.KEY_PREVIEW_BACKGROUND);

        // The key preview is placed vertically above the top edge of the parent key with an
        // arbitrary offset.
        int previewY = bubble
                ? key.getY() - previewHeight - bubbleGap + CoordinateUtils.y(originCoords) // Myna: above the key
                : key.getY() - previewHeight + key.getHeight() - mParams.mPreviewOffset
                + CoordinateUtils.y(originCoords);

        ViewLayoutUtils.placeViewAt(keyPreviewView, previewX, previewY, previewWidth, previewHeight);
        keyPreviewView.setPivotX(previewWidth / 2.0f);
        keyPreviewView.setPivotY(previewHeight);
    }

    void showKeyPreview(final Key key, final KeyPreviewView keyPreviewView) {
        keyPreviewView.setVisibility(View.VISIBLE);
        mShowingKeyPreviewViews.put(key, keyPreviewView);
        if (isBubble()) {
            // Myna: a short pop out of the key (pivot: bottom centre, set in placeKeyPreview); the system's animation
            // scale applies, so "remove animations" shows it at once
            keyPreviewView.animate().cancel();
            keyPreviewView.setScaleX(BUBBLE_POP_FROM);
            keyPreviewView.setScaleY(BUBBLE_POP_FROM);
            keyPreviewView.animate().scaleX(1f).scaleY(1f).setDuration(BUBBLE_POP_MS)
                    .setInterpolator(POP_INTERPOLATOR).start();
        }
    }

    // Myna: the Gboard-style bubble (themes that use @drawable/myna_key_preview_bubble as keyPreviewBackground)
    private static final float BUBBLE_WIDTH = 1.3f;       // of the key's drawn width
    private static final float BUBBLE_HEIGHT = 1.15f;     // of the key's height
    private static final float BUBBLE_GAP_DP = 3f;        // between the key's top and the bubble
    private static final float BUBBLE_ELEVATION_DP = 3f;
    private static final float BUBBLE_POP_FROM = 0.82f;
    private static final long BUBBLE_POP_MS = 70;
    private static final DecelerateInterpolator POP_INTERPOLATOR = new DecelerateInterpolator();

    private boolean isBubble() {
        return mParams.mPreviewBackgroundResId == R.drawable.myna_key_preview_bubble;
    }

}
