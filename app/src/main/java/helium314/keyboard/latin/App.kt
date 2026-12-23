// SPDX-License-Identifier: Apache-2.0 AND GPL-3.0-only
package helium314.keyboard.latin

import android.app.Application
import android.content.Context
import android.os.Build
import helium314.keyboard.keyboard.emoji.SupportedEmojis
import helium314.keyboard.latin.define.DebugFlags
import helium314.keyboard.latin.dictionary.ExpandableDictionaryUtils
import helium314.keyboard.latin.settings.Defaults
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.FoldableUtils
import helium314.keyboard.latin.utils.LayoutUtilsCustom
import helium314.keyboard.latin.utils.Log
import helium314.keyboard.latin.utils.SubtypeSettings
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.latin.utils.upgradeToolbarPrefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        app = this
        val ctx: Context = this
        DebugFlags.init(this) // needed by several other inits, so do it first

        // Myna: these two go first and not in parallel. SubtypeSettings.init below reads Settings (isTablet) and the
        // defaults while it starts; run side by side it crashed the app at start whenever the phone was busy.
        Settings.init(ctx)
        Defaults.initDynamicDefaults(ctx)

        val scope = CoroutineScope(Dispatchers.Default)
        // other inits can be in parallel, except what depends on SubtypeSettings
        val jobs = listOf(
            scope.launch {
                SubtypeSettings.init(ctx)
                RichInputMethodManager.init(ctx)
                checkVersionUpgrade(ctx)
            },
            scope.launch { FoldableUtils.init(ctx) },
            // upgrade toolbar on every debug apk start because we may work on adding a new toolbar key
            scope.launch { if (BuildConfig.DEBUG) upgradeToolbarPrefs(prefs()) },
            scope.launch { transferOldPinnedClips(ctx) }, // todo: remove in a few months, maybe end 2026
        )
        runBlocking { jobs.joinAll() } // word should be finished before anything else is started
        // Myna: hand Myna's own code (module :myna) its way into the keyboard: Hinglish, teaching words, word checks.
        // After the joins above, because it reads the subtypes SubtypeSettings.init loads.
        com.aniket.voicebubble.Keyboard.link = MynaKeyboardLink(this).also { link ->
            android.os.Handler(mainLooper).post { runCatching { link.hinglishInIndiaOnce() } } // Myna 2.7
        }
        MynaLearnedWords.init(this) // Myna: where learned and protected words are kept (files/myna)
        MynaAim.init(this) // Myna: the user's learned aim offsets (files/myna/aim_offsets.txt), loaded in the background
        MynaKeyTargets.init(this) // Myna: "Bigger likely keys" builds its letter table from the dictionaries when turned on
        MynaPhrases.init(this) // Myna: whole-phrase suggestions (files/myna/phrases.txt), loaded in the background
        com.aniket.voicebubble.Look.defaults(this) // Myna: a light app and a dark keyboard until the user picks otherwise
        com.aniket.voicebubble.Updater.schedule(this) // Myna: the hourly background update check, also for people who never open the app
        com.aniket.voicebubble.Analytics.start(this, prefs()) // Myna: anonymous usage counts + crash frames (off in Settings), keyboard switch changes

        scope.launch { // do some uncritical work in background for faster startup
            SupportedEmojis.load(this@App)
            ExpandableDictionaryUtils.initUpToDateDicts(this@App)
            LayoutUtilsCustom.removeMissingLayouts(this@App)
            val packageInfo = packageManager.getPackageInfo(packageName, 0)
            @Suppress("DEPRECATION")
            Log.i(
                "startup", "Starting ${applicationInfo.processName} version ${packageInfo.versionName} (${
                    packageInfo.versionCode
                }) on Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})"
            )
        }
    }

    companion object {
        // used so JniUtils can access application once
        private var app: App? = null
        fun getApp(): App? {
            val application = app
            app = null
            return application
        }
    }
}
