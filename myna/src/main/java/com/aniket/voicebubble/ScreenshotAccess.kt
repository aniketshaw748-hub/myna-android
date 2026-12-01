// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/**
 * The permission the keyboard needs to see a screenshot the moment it is taken (the paste chip, see
 * `MynaScreenshots` in the keyboard). A keyboard cannot ask for a permission itself, so Myna's Settings asks.
 *
 * Android 13 and newer: READ_MEDIA_IMAGES. On 14 and newer the user may allow only "selected photos";
 * new screenshots are never among those, so that counts as not granted (READ_MEDIA_IMAGES itself stays denied
 * then, because the manifest declares READ_MEDIA_VISUAL_USER_SELECTED). Android 12 and older: READ_EXTERNAL_STORAGE.
 */
object ScreenshotAccess {
    /** The permission to request on this phone. */
    val permission: String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) Manifest.permission.READ_MEDIA_IMAGES
        else Manifest.permission.READ_EXTERNAL_STORAGE

    /** True only with full access to images ("selected photos" is not enough). */
    fun granted(c: Context): Boolean =
        c.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
}
