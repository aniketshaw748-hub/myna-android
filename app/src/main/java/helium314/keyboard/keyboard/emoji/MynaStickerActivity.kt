// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.emoji

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.WindowInsets
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.aniket.voicebubble.Brand
import com.aniket.voicebubble.Icons
import com.aniket.voicebubble.VaultUris
import helium314.keyboard.latin.R
import com.aniket.voicebubble.R as MynaR

/**
 * Myna: the two things stickers need a real screen for, because a keyboard can't show Android's pickers itself.
 * - [FOLDER]: Android's folder picker, opened at WhatsApp's sticker folder; see-through, gone as soon as he has picked.
 *   The permission is kept for reading only.
 * - [PHOTO]: the photo picker, then a page to move and zoom the picture in a square, add a line above and below, and
 *   save it to "Mine".
 * Back in the chat, the emoji key leads to the Stickers page again ([MynaStickers.requestOpen]). Not exported.
 */
class MynaStickerActivity : Activity() {
    private var crop: CropView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) { // made again after the phone was short of memory
            if (savedInstanceState.getBoolean(EDITING)) finish() // the photo is gone: he picks it again
            return // else the picker is still open above, and its answer comes to this new instance
        }
        val photo = intent.getStringExtra(MODE) == PHOTO
        val picks = if (photo) photoPickers() else listOf(folderPicker())
        // the first picker this phone has
        for (i in picks) if (runCatching { startActivityForResult(i, if (photo) PHOTO_CODE else FOLDER_CODE) }.isSuccess) return
        toast(R.string.myna_sticker_no_picker)
        finish()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(EDITING, crop != null)
    }

    private fun folderPicker() = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
        intent.getStringExtra(PACKAGE)?.let { putExtra(DocumentsContract.EXTRA_INITIAL_URI, MynaStickerFolder.startAt(it)) }
    }

    private fun photoPickers() = listOfNotNull(
        if (Build.VERSION.SDK_INT >= 33) Intent(MediaStore.ACTION_PICK_IMAGES).setType("image/*") else null,
        Intent(Intent.ACTION_GET_CONTENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE))

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        val uri = data?.data
        // only another app's content: a picker can't point Myna at its own files
        if (resultCode != RESULT_OK || uri == null || !VaultUris.acceptable(uri, packageName)) { finish(); return }
        if (requestCode == FOLDER_CODE) {
            val ok = runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }.isSuccess
            toast(if (ok) R.string.myna_sticker_folder_added else R.string.myna_sticker_folder_refused)
            if (ok) {
                val app = applicationContext
                MynaGif.worker.execute { runCatching { MynaStickers.folder(app).rescan() } } // ready by the time he is back
                MynaStickers.requestOpen(MynaStickers.Request(MynaStickers.Source.MINE), afterScreen = true)
            }
            finish()
            return
        }
        MynaStickers.worker.execute {
            val pic = runCatching { contentResolver.openInputStream(uri)?.use { MynaStickerFolder.readAtMost(it, MAX_PHOTO) } }.getOrNull()
                ?.let { MynaStickerFit.decode(it, 1600) }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (pic == null) { toast(R.string.myna_sticker_photo_unreadable); finish() } else edit(pic)
            }
        }
    }

    private fun toast(res: Int) = Toast.makeText(this, res, Toast.LENGTH_LONG).show()

    // ---------------------------------------------------------------- the photo page

    private fun edit(photo: Bitmap) {
        val d = resources.displayMetrics.density
        fun dp(v: Float) = (v * d).toInt()
        val dark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val ground = if (dark) Color.rgb(31, 26, 23) else Brand.OAT
        val raised = if (dark) Color.rgb(61, 53, 47) else Color.WHITE
        val ink = if (dark) Brand.OAT else Brand.INK
        val muted = (ink and 0xFFFFFF) or (184 shl 24)
        val set = if (dark) Icons.Look.APP_DARK else Icons.Look.APP_LIGHT
        fun round(color: Int, r: Float) = GradientDrawable().apply { cornerRadius = dp(r).toFloat(); setColor(color) }

        val view = CropView(this, photo).also { crop = it }
        val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(ImageView(this).apply {
            setImageDrawable(Icons.get(context, MynaR.drawable.ic_myna_close, set))
            setPadding(dp(14f), dp(14f), dp(14f), dp(14f))
            contentDescription = getString(R.string.myna_sticker_close)
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(dp(48f), dp(48f)))
        head.addView(TextView(this).apply { setText(R.string.myna_sticker_photo_title); Brand.type(this, 700, 20f); setTextColor(ink) },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(4f) })
        page.addView(head, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(56f)))

        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20f), 0, dp(20f), dp(16f)) }
        body.addView(view, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        body.addView(TextView(this).apply {
            setText(R.string.myna_sticker_photo_hint); Brand.type(this, 450, 13.5f); setTextColor(muted); gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10f) })
        fun line(hint: Int, changed: (String) -> Unit) = EditText(this).apply {
            setHint(hint)
            Brand.type(this, 550, 16f)
            setTextColor(ink)
            setHintTextColor(muted)
            isSingleLine = true
            filters = arrayOf(InputFilter.LengthFilter(MynaStickerMake.MAX_CHARS))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            background = round(raised, 14f)
            setPadding(dp(16f), 0, dp(16f), 0)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) = changed(s?.toString().orEmpty())
            })
        }
        val field = { top: Float -> LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(50f)).apply { topMargin = dp(top) } }
        body.addView(line(R.string.myna_sticker_top_text) { view.upper = it; view.invalidate() }, field(14f))
        body.addView(line(R.string.myna_sticker_bottom_text) { view.lower = it; view.invalidate() }, field(8f))
        if (view.clear) body.addView(android.widget.Switch(this).apply {
            setText(R.string.myna_sticker_white_edge)
            Brand.type(this, 550, 16f)
            setTextColor(ink)
            isChecked = true
            setOnCheckedChangeListener { _, on -> view.edge = on }
        }, field(8f))
        val save = TextView(this).apply {
            setText(R.string.myna_sticker_save_photo)
            Brand.type(this, 700, 17f)
            gravity = Gravity.CENTER
            setTextColor(if (dark) Brand.INK else Brand.OAT)
            background = round(if (dark) Brand.MELON else Brand.INK, 26f)
            Brand.pressable(this)
        }
        save.setOnClickListener { save.isEnabled = false; save.alpha = 0.6f; keep(view) { save.isEnabled = true; save.alpha = 1f } }
        body.addView(save, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(52f)).apply { topMargin = dp(16f) })
        page.addView(ScrollView(this).apply { addView(body) }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        val root = FrameLayout(this).apply { setBackgroundColor(ground); addView(page) }
        root.setOnApplyWindowInsetsListener { v, i -> // edge to edge: clear of the bars and of the keyboard
            if (Build.VERSION.SDK_INT >= 30) i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime() or WindowInsets.Type.displayCutout())
                .let { v.setPadding(it.left, it.top, it.right, it.bottom) }
            else @Suppress("DEPRECATION") v.setPadding(i.systemWindowInsetLeft, i.systemWindowInsetTop, i.systemWindowInsetRight, i.systemWindowInsetBottom)
            i
        }
        setContentView(root)
        @Suppress("DEPRECATION")
        if (!dark) root.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
    }

    private fun keep(v: CropView, failed: () -> Unit) {
        val app = applicationContext
        val place = v.place()
        val upper = v.upper
        val lower = v.lower
        val edge = v.edge
        MynaStickers.sender.execute {
            val s = runCatching { MynaStickerFit.still(MynaStickerMake.photo(v.photo, place, upper, lower, edge)) }.getOrNull()
                ?.let { MynaStickers.store(app).addMade(it, saved = true) }
            runOnUiThread {
                if (s == null) { toast(R.string.myna_sticker_failed); failed(); return@runOnUiThread }
                toast(R.string.myna_sticker_saved_photo)
                MynaStickers.requestOpen(MynaStickers.Request(MynaStickers.Source.MINE), afterScreen = true)
                finish()
            }
        }
    }

    /** The square the sticker is cut from: drag moves the photo, two fingers zoom it; the meme lines show as they will be. */
    private class CropView(c: Context, val photo: Bitmap) : View(c) {
        var upper = ""
        var lower = ""
        var edge = true
        /** A see-through picture (a cut-out): it may be smaller than the square. */
        val clear = MynaStickerMake.seeThrough(photo)
        private val pen = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        private val board = Paint()
        // the photo on the 512x512 canvas: its middle and its scale
        private var cx = 256f
        private var cy = 256f
        private val least = if (clear) 512f / maxOf(photo.width, photo.height) else 512f / minOf(photo.width, photo.height)
        private var k = least
        private var lastX = 0f
        private var lastY = 0f
        private var fingers = 0
        private val pinch = ScaleGestureDetector(c, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean {
                val new = (k * d.scaleFactor).coerceIn(least, least * 6)
                val fx = (d.focusX - (width - side()) / 2f) * 512f / side()
                val fy = d.focusY * 512f / side()
                cx = fx + (cx - fx) * new / k
                cy = fy + (cy - fy) * new / k
                k = new
                settle()
                return true
            }
        })

        init { contentDescription = c.getString(R.string.myna_sticker_photo_hint) }

        fun place() = RectF(cx - photo.width * k / 2, cy - photo.height * k / 2, cx + photo.width * k / 2, cy + photo.height * k / 2)

        /** The photo always covers the square (a cut-out always stays inside it, as far as it fits). */
        private fun settle() {
            fun held(mid: Float, size: Float): Float { val room = kotlin.math.abs(size - 512f) / 2; return mid.coerceIn(256f - room, 256f + room) }
            cx = held(cx, photo.width * k)
            cy = held(cy, photo.height * k)
            invalidate()
        }

        override fun onMeasure(w: Int, h: Int) { // a square, never so high that the lines below it are out of reach
            val side = minOf(MeasureSpec.getSize(w), (resources.displayMetrics.heightPixels * 0.5f).toInt())
            setMeasuredDimension(MeasureSpec.getSize(w), side)
        }

        private fun side() = minOf(width, height)

        override fun onDraw(c: Canvas) {
            val s = side()
            c.translate((width - s) / 2f, 0f)
            c.scale(s / 512f, s / 512f)
            c.save()
            c.clipPath(Path().apply { addRoundRect(RectF(0f, 0f, 512f, 512f), 40f, 40f, Path.Direction.CW) })
            for (y in 0 until 16) for (x in 0 until 16) { // see-through parts
                board.color = if ((x + y) % 2 == 0) Color.rgb(226, 222, 214) else Color.rgb(204, 199, 190)
                c.drawRect(x * 32f, y * 32f, x * 32f + 32f, y * 32f + 32f, board)
            }
            c.drawBitmap(photo, null, place(), pen)
            c.restore()
            MynaStickerMake.lines(c, upper, lower)
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            parent?.requestDisallowInterceptTouchEvent(true)
            pinch.onTouchEvent(e)
            if (e.actionMasked == MotionEvent.ACTION_DOWN || e.pointerCount != fingers) { lastX = e.x; lastY = e.y; fingers = e.pointerCount }
            else if (e.actionMasked == MotionEvent.ACTION_MOVE && !pinch.isInProgress && side() > 0) {
                cx += (e.x - lastX) * 512f / side()
                cy += (e.y - lastY) * 512f / side()
                lastX = e.x
                lastY = e.y
                settle()
            }
            if (e.actionMasked == MotionEvent.ACTION_UP) { fingers = 0; performClick() }
            return true
        }

        override fun performClick(): Boolean { super.performClick(); return true }
    }

    companion object {
        const val MODE = "mode"
        const val PACKAGE = "package"
        const val FOLDER = "folder"
        const val PHOTO = "photo"
        private const val EDITING = "editing"
        private const val FOLDER_CODE = 1
        private const val PHOTO_CODE = 2
        private const val MAX_PHOTO = 40L * 1024 * 1024
    }
}
