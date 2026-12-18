// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.clipboard

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.LruCache
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import com.aniket.voicebubble.Brand
import helium314.keyboard.latin.ClipboardHistoryEntry
import helium314.keyboard.latin.database.ClipboardDao
import helium314.keyboard.latin.utils.Log
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Myna: what the clipboard panel's three pages share. The cards (rounded tiles in the key colour, like the menu's),
 * the melon flash that says "pasted", and one quiet background thread for screenshot thumbnails and past dictations.
 */
internal object ClipboardLook {
    private const val TAG = "ClipboardLook"
    private const val THUMB_PX = 320     // the short side of a thumbnail: sharp in a ~90dp cell on a 3x screen

    /** One low-priority thread: decoding pictures and reading the dictation history never touch the main thread. */
    val worker: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "MynaClipboard").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
    }

    /** A card's background: 14dp corners, [color]. Every card gets its own, so one can flash alone. */
    fun card(context: Context, color: Int) = GradientDrawable().apply {
        cornerRadius = 14 * context.resources.displayMetrics.density
        setColor(color)
    }

    /** "It worked": the card turns melon and fades back to [rest] (~200 ms). */
    fun flash(view: View, rest: Int) {
        val bg = view.background as? GradientDrawable ?: return
        ValueAnimator.ofArgb(Brand.MELON, rest).apply {
            duration = 220
            addUpdateListener { bg.setColor(it.animatedValue as Int) }
            start()
        }
    }

    /** The same blink for a picture card, laid over the picture as a see-through melon that fades out. */
    fun flashOver(view: View) {
        val overlay = card(view.context, Brand.MELON).apply { alpha = 150 }
        view.foreground = overlay
        ValueAnimator.ofInt(150, 0).apply {
            duration = 260
            addUpdateListener { overlay.alpha = it.animatedValue as Int }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (view.foreground === overlay) view.foreground = null
                }
            })
            start()
        }
    }

    /** The card sinks a little while a finger is on it (as [Brand.pressable] does, without taking the touch listener). */
    fun press(view: View, down: Boolean) {
        if (down) view.animate().scaleX(0.97f).scaleY(0.97f).setDuration(90).start()
        else view.animate().scaleX(1f).scaleY(1f).setDuration(160).start()
    }

    /** [color], unless it is (nearly) the same as the background, as in themes without key borders: then a soft step towards [ink]. */
    fun visibleOn(fill: Int, color: Int, ink: Int): Int =
        if (Math.abs(Color.luminance(color) - Color.luminance(fill)) > 0.02f) color
        else Color.rgb(
            (Color.red(fill) + (Color.red(ink) - Color.red(fill)) * 0.09f).toInt(),
            (Color.green(fill) + (Color.green(ink) - Color.green(fill)) * 0.09f).toInt(),
            (Color.blue(fill) + (Color.blue(ink) - Color.blue(fill)) * 0.09f).toInt())

    /** Text on an [ink]-coloured pill: the background colour, or a plain dark/light when the background is see-through (background image). */
    fun onInk(fill: Int, ink: Int): Int =
        if (Color.alpha(fill) == 255) fill
        else if (Color.luminance(ink) > 0.5f) Brand.INK else Brand.OAT

    // ---- thumbnails -------------------------------------------------------------------

    private val thumbs = object : LruCache<String, Bitmap>(12 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    /** Myna: memory is short (MynaMemory): the thumbnails go; they are decoded again when shown. */
    fun trimMemory() = thumbs.evictAll()

    /** Shows [entry]'s picture in [image], decoded small on [worker]; a file that is not a picture shows its type and label in [label]. */
    fun loadThumb(entry: ClipboardHistoryEntry, image: ImageView, label: TextView) {
        val name = entry.filename ?: return
        image.tag = name
        image.scaleType = ImageView.ScaleType.CENTER_CROP
        label.visibility = View.GONE
        thumbs.get(name)?.let { image.setImageBitmap(it); return }
        image.setImageDrawable(null)
        worker.execute {
            val bitmap = decode(File(ClipboardDao.clipFilesDir, name))
            image.post {
                if (image.tag != name) return@post   // the cell shows another clip by now
                if (bitmap != null) {
                    thumbs.put(name, bitmap)
                    image.setImageBitmap(bitmap)
                    return@post
                }
                image.scaleType = ImageView.ScaleType.CENTER_INSIDE
                entry.setImageAndDescription(image, label)   // as HeliBoard shows a file it can't draw
                label.visibility = if (label.text.isNullOrEmpty()) View.GONE else View.VISIBLE
            }
        }
    }

    private fun decode(file: File): Bitmap? {
        try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, bounds)
            val short = minOf(bounds.outWidth, bounds.outHeight)
            if (short <= 0) return null
            var sample = 1
            while (short / (sample * 2) >= THUMB_PX) sample *= 2
            val bitmap = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
            val got = minOf(bitmap.width, bitmap.height)
            if (got <= THUMB_PX * 5 / 4) return bitmap
            val scale = THUMB_PX.toFloat() / got
            val small = Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).toInt().coerceAtLeast(1),
                (bitmap.height * scale).toInt().coerceAtLeast(1), true)
            if (small !== bitmap) bitmap.recycle()
            return small
        } catch (e: Throwable) { // OutOfMemoryError included: a thumbnail is never worth a crash
            Log.w(TAG, "could not decode ${file.name}", e)
            return null
        }
    }
}
