/*
 * Copyright (C) 2014 The Android Open Source Project
 * modified
 * SPDX-License-Identifier: Apache-2.0 AND GPL-3.0-only
 */

package helium314.keyboard.latin.settings;

public class SettingsValuesForSuggestion {
    public final boolean mBlockPotentiallyOffensive;

    public SettingsValuesForSuggestion(
            final boolean blockPotentiallyOffensive,
            final boolean spaceAwareGesture,
            final boolean mynaAimAssist
            ) {
        mBlockPotentiallyOffensive = blockPotentiallyOffensive;
        mSpaceAwareGesture = spaceAwareGesture;
        mMynaAimAssist = mynaAimAssist;
    }

    public final boolean mSpaceAwareGesture;
    // Myna: aim assist touch model in the native typing decoder (tap typing only)
    public final boolean mMynaAimAssist;
}
