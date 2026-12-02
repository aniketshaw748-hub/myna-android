// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.app.job.JobParameters
import android.app.job.JobService

/**
 * Android runs this about once an hour, on any network ([Updater.schedule]): it looks for a new app
 * or speech model, downloads what is newer and installs the app update quietly. Nothing to tap.
 */
class UpdateJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        Analytics.flush()                           // counts from a phone that rarely opens the app go out here
        Updater.run(this, force = false) { jobFinished(params, false) }
        return true                                 // still working on another thread
    }

    /** Android took the slot back (network gone, time up). A download keeps its part file and resumes next time. */
    override fun onStopJob(params: JobParameters) = false

    companion object { const val ID = 7301 }
}
