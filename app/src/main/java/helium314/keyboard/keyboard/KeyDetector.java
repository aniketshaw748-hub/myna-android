/*
 * Copyright (C) 2010 The Android Open Source Project
 * modified
 * SPDX-License-Identifier: Apache-2.0 AND GPL-3.0-only
 */

package helium314.keyboard.keyboard;

import helium314.keyboard.latin.MynaAim;
import helium314.keyboard.latin.MynaAimOffsets;
import helium314.keyboard.latin.MynaKeyTargets;

import java.util.List;

/**
 * This class handles key detection.
 */
public class KeyDetector {
    private final int mKeyHysteresisDistanceSquared;
    private final int mKeyHysteresisDistanceForSlidingModifierSquared;

    private Keyboard mKeyboard;
    private int mCorrectionX;
    private int mCorrectionY;
    // Myna: the main keyboard's detector moves taps by the user's aim offsets (MynaAim) before choosing the key
    private boolean mMynaAim;

    public KeyDetector() {
        this(0.0f /* keyHysteresisDistance */, 0.0f /* keyHysteresisDistanceForSlidingModifier */);
    }

    /**
     * Key detection object constructor with key hysteresis distances.
     *
     * @param keyHysteresisDistance if the pointer movement distance is smaller than this, the
     * movement will not be handled as meaningful movement. The unit is pixel.
     * @param keyHysteresisDistanceForSlidingModifier the same parameter for sliding input that
     * starts from a modifier key such as shift and symbols key.
     */
    public KeyDetector(final float keyHysteresisDistance,
            final float keyHysteresisDistanceForSlidingModifier) {
        mKeyHysteresisDistanceSquared = (int)(keyHysteresisDistance * keyHysteresisDistance);
        mKeyHysteresisDistanceForSlidingModifierSquared = (int)(
                keyHysteresisDistanceForSlidingModifier * keyHysteresisDistanceForSlidingModifier);
    }

    public void setKeyboard(final Keyboard keyboard, final float correctionX,
            final float correctionY) {
        if (keyboard == null) {
            throw new NullPointerException();
        }
        mCorrectionX = (int)correctionX;
        mCorrectionY = (int)correctionY;
        mKeyboard = keyboard;
        mResolveKeyboard = null; // Myna: the corrections may have changed: resolve taps again
    }

    public int getKeyHysteresisDistanceSquared(final boolean isSlidingFromModifier) {
        return isSlidingFromModifier
                ? mKeyHysteresisDistanceForSlidingModifierSquared : mKeyHysteresisDistanceSquared;
    }

    public int getTouchX(final int x) {
        return x + mCorrectionX;
    }

    // TODO: Remove vertical correction.
    public int getTouchY(final int y) {
        return y + mCorrectionY;
    }

    // Myna: aim offsets. Only MainKeyboardView turns them on; MynaAim itself applies them only on letter layouts.
    public void setMynaAim(final boolean enabled) {
        mMynaAim = enabled;
    }

    /** Myna: x of a tap at (x, y) in keyboard coordinates, after aim offsets: where the key is chosen and decoded. */
    public int getAimedTouchX(final int x, final int y) {
        resolve(x, y);
        return mResolvedX;
    }

    /** Myna: y of a tap at (x, y) in keyboard coordinates, after aim offsets. */
    public int getAimedTouchY(final int x, final int y) {
        resolve(x, y);
        return mResolvedY;
    }

    // Myna: the last point resolved (key choice, the decoder's coordinates and hysteresis all ask about the same tap)
    private int mResolveInX = Integer.MIN_VALUE;
    private int mResolveInY = Integer.MIN_VALUE;
    private int mResolveVersion = -1;
    private Keyboard mResolveKeyboard;
    private boolean mResolveAim;
    private int mResolvedX;
    private int mResolvedY;
    private Key mResolvedKey;

    /**
     * Myna: the key under the tap at (x, y) and the point it is judged at, once per tap from one model state (cached
     * until the point, the keyboard or MynaAim's model changes). The aim offsets move a tap only between letters: a tap
     * on a key that is not a letter (space, shift, delete, ?123, comma, enter...) stays where it is, and a letter tap is
     * never moved onto such a key or off every key (MynaAimOffsets.keepsShift). At most two hit tests, no allocation.
     */
    private void resolve(final int x, final int y) {
        final int version = MynaAim.getVersion();
        final int targets = mMynaAim ? MynaKeyTargets.stamp() : 0; // the word so far changes "Bigger likely keys"
        if (x == mResolveInX && y == mResolveInY && version == mResolveVersion && mKeyboard == mResolveKeyboard
                && mMynaAim == mResolveAim && targets == mResolveTargets) {
            return;
        }
        mResolveInX = x;
        mResolveInY = y;
        mResolveVersion = version;
        mResolveKeyboard = mKeyboard;
        mResolveAim = mMynaAim;
        mResolveTargets = targets;
        final int touchX = getTouchX(x);
        final int touchY = getTouchY(y);
        mResolvedX = touchX;
        mResolvedY = touchY;
        mResolvedKey = mKeyboard == null ? null : keyAt(touchX, touchY);
        if (!mMynaAim || mKeyboard == null) return;
        aim(touchX, touchY);
        // Myna: "Bigger likely keys" (on by default, works with aim assist): near a letter's border, the letter that fits the word so far
        mResolvedKey = MynaKeyTargets.choose(mKeyboard, mResolvedKey, mResolvedX, mResolvedY);
    }

    private int mResolveTargets;

    // Myna: aim offsets, part of resolve
    private void aim(final int touchX, final int touchY) {
        if (!MynaAim.isEnabled()) return;
        final int rawCode = mResolvedKey == null ? MynaAimOffsets.NO_KEY : mResolvedKey.getCode();
        if (rawCode != MynaAimOffsets.NO_KEY && !MynaAimOffsets.isLetterCode(rawCode)) return;
        final int shiftedX = MynaAim.aimX(touchX, touchY);
        final int shiftedY = MynaAim.aimY(touchX, touchY);
        if (shiftedX == touchX && shiftedY == touchY) return;
        final Key shifted = keyAt(shiftedX, shiftedY);
        if (MynaAimOffsets.keepsShift(rawCode, shifted == null ? MynaAimOffsets.NO_KEY : shifted.getCode())) {
            mResolvedX = shiftedX;
            mResolvedY = shiftedY;
            mResolvedKey = shifted;
        }
    }

    public Keyboard getKeyboard() {
        return mKeyboard;
    }

    public boolean alwaysAllowsKeySelectionByDraggingFinger() {
        return false;
    }

    /**
     * Detect the key whose hitbox the touch point is in.
     *
     * @param x The x-coordinate of a touch point
     * @param y The y-coordinate of a touch point
     * @return the key that the touch point hits.
     */
    public Key detectHitKey(final int x, final int y) {
        if (mKeyboard == null) {
            return null;
        }
        resolve(x, y); // Myna: was a hit test at getTouchX(x), getTouchY(y)
        return mResolvedKey;
    }

    // Myna: the key under a point in keyboard coordinates (HeliBoard's detectHitKey body, with an indexed loop)
    private Key keyAt(final int touchX, final int touchY) {
        int minDistance = Integer.MAX_VALUE;
        Key primaryKey = null;
        final List<Key> keys = mKeyboard.getNearestKeys(touchX, touchY);
        for (int i = 0, n = keys.size(); i < n; i++) {
            final Key key = keys.get(i);
            // An edge key always has its enlarged hitbox to respond to an event that occurred in
            // the empty area around the key. (@see Key#markAsLeftEdge(KeyboardParams)} etc.)
            if (!key.isOnKey(touchX, touchY)) {
                continue;
            }
            final int distance = key.squaredDistanceToEdge(touchX, touchY);
            if (distance > minDistance) {
                continue;
            }
            // To take care of hitbox overlaps, we compare key's code here too.
            if (primaryKey == null || distance < minDistance
                    || key.getCode() > primaryKey.getCode()) {
                minDistance = distance;
                primaryKey = key;
            }
        }
        return primaryKey;
    }
}
