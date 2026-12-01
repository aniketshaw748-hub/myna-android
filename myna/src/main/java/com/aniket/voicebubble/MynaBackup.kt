// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.app.backup.BackupAgent
import android.app.backup.BackupDataInput
import android.app.backup.BackupDataOutput
import android.content.Context
import android.os.ParcelFileDescriptor

/**
 * Android's own backup, for settings and words only: the files are picked by the rules in the keyboard's
 * res/xml (myna_backup_rules.xml, myna_data_extraction_rules.xml), and Android copies them itself (full backup, the
 * key-value calls below are never used). This agent is here for one thing after a restore: sharing to train Myna
 * goes back to off. The share id and what was shared are not restored, so sharing would carry on under a new id that
 * "Delete everything I shared" could not reach; the user turns it on again if they want it.
 */
class MynaBackup : BackupAgent() {
    override fun onBackup(oldState: ParcelFileDescriptor?, data: BackupDataOutput?, newState: ParcelFileDescriptor?) {}

    override fun onRestore(data: BackupDataInput?, appVersionCode: Int, newState: ParcelFileDescriptor?) {}

    override fun onRestoreFinished() {
        getSharedPreferences("settings", Context.MODE_PRIVATE).edit().remove("donate").commit()
    }
}
