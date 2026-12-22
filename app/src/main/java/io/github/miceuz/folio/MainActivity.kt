package io.github.miceuz.folio

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.view.View
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.core.os.BundleCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.io.File
import kotlin.concurrent.thread

class MainActivity : Activity() {

    private lateinit var pages: ZoomRecyclerView
    private lateinit var openButton: Button
    private lateinit var counter: TextView
    private lateinit var saveButton: TextView
    private val layout by lazy { LinearLayoutManager(this) }

    private var doc: PdfDoc? = null
    private var adapter: PageAdapter? = null
    private var uri: Uri? = null

    private val hideCounter = Runnable { counter.animate().alpha(0f).setDuration(300) }
    private val hideSave = Runnable {
        saveButton.animate().alpha(0f).setDuration(300)
            .withEndAction { saveButton.visibility = View.INVISIBLE }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_main)
        pages = findViewById(R.id.pages)
        openButton = findViewById(R.id.open)
        counter = findViewById(R.id.counter)
        saveButton = findViewById(R.id.save)

        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.root)) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            pages.setInsets(bars.top, bars.bottom)
            saveButton.translationX = -bars.right.toFloat()
            saveButton.translationY = -bars.bottom.toFloat()
            insets
        }

        pages.layoutManager = layout
        pages.setItemViewCacheSize(2)
        pages.onWidthChanged = ::onWidthChanged
        pages.onZoomSettled = { scale ->
            adapter?.let {
                it.renderScale = minOf(scale, 2f)
                it.notifyItemRangeChanged(0, it.itemCount)
            }
        }
        pages.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                if (dy != 0) {
                    showCounter()
                    showSave()
                }
            }
        })

        openButton.setOnClickListener {
            val pick = Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/pdf")
            startActivityForResult(pick, REQ_OPEN)
        }

        saveButton.setOnClickListener { save() }

        val saved = savedInstanceState?.let { BundleCompat.getParcelable(it, KEY_URI, Uri::class.java) }
        (saved ?: intent?.data)?.let(::load)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_OPEN && resultCode == RESULT_OK) data?.data?.let(::load)
        if (requestCode == REQ_SAVE && resultCode == RESULT_OK) data?.data?.let(::saveTo)
    }

    // Any touch brings the save button back, so PDFs too short to scroll can be saved too.
    // Posted, so the touch that reveals the button can't also press it.
    override fun onUserInteraction() {
        super.onUserInteraction()
        pages.post(::showSave)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        uri?.let { outState.putParcelable(KEY_URI, it) }
    }

    override fun onDestroy() {
        super.onDestroy()
        doc?.close()
    }

    private fun load(u: Uri) {
        val d = try {
            PdfDoc(contentResolver, u)
        } catch (e: Exception) {
            Toast.makeText(this, R.string.cant_open, Toast.LENGTH_LONG).show()
            return
        }
        doc?.close()
        doc = d
        uri = u
        val a = PageAdapter(d, resources.getDimensionPixelSize(R.dimen.page_gap))
        a.pageWidth = pageWidth(pages.width)
        adapter = a
        pages.doc = d
        pages.resetZoom()
        pages.adapter = a
        pages.visibility = View.VISIBLE
        openButton.visibility = View.GONE
        showCounter()
        showSave()
    }

    private fun save() {
        val src = uri ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            copyInBackground(R.string.saved_downloads) {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, fileName(src))
                    put(MediaStore.MediaColumns.MIME_TYPE, "application/pdf")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val dst = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: error("insert failed")
                try {
                    contentResolver.openInputStream(src)!!.use { input ->
                        contentResolver.openOutputStream(dst)!!.use { input.copyTo(it) }
                    }
                    val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                    check(contentResolver.update(dst, done, null, null) == 1)
                } catch (e: Exception) {
                    runCatching { contentResolver.delete(dst, null, null) }
                    throw e
                }
            }
        } else {
            val create = Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/pdf")
                .putExtra(Intent.EXTRA_TITLE, fileName(src))
            startActivityForResult(create, REQ_SAVE)
        }
    }

    // Android 8-9. Goes through a temp file: the user may pick the source itself to
    // overwrite, and opening it for writing truncates it.
    private fun saveTo(dst: Uri) {
        val src = uri ?: return
        copyInBackground(R.string.saved) {
            val tmp = File.createTempFile("save", ".pdf", cacheDir)
            try {
                contentResolver.openInputStream(src)!!.use { input ->
                    tmp.outputStream().use { input.copyTo(it) }
                }
                try {
                    contentResolver.openOutputStream(dst, "wt")!!.use { out ->
                        tmp.inputStream().use { it.copyTo(out) }
                    }
                } catch (e: Exception) {
                    runCatching { DocumentsContract.deleteDocument(contentResolver, dst) }
                    throw e
                }
            } finally {
                tmp.delete()
            }
        }
    }

    private fun copyInBackground(okMessage: Int, copy: () -> Unit) {
        saveButton.isEnabled = false
        thread {
            val message = try {
                copy()
                okMessage
            } catch (e: Exception) {
                R.string.cant_save
            }
            runOnUiThread {
                saveButton.isEnabled = true
                Toast.makeText(applicationContext, message, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun fileName(u: Uri): String {
        val name = runCatching {
            contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        }.getOrNull()
        if (name.isNullOrBlank()) return "document.pdf"
        return if (name.endsWith(".pdf", ignoreCase = true)) name else "$name.pdf"
    }

    private fun pageWidth(viewWidth: Int) =
        maxOf(0, viewWidth - 2 * resources.getDimensionPixelSize(R.dimen.page_gap))

    // Device rotated (or window resized): refit pages to the new width and keep
    // the same spot of the same page at the top of the screen.
    private fun onWidthChanged(width: Int) {
        val a = adapter ?: return
        val first = layout.findFirstVisibleItemPosition()
        var fraction = 0f
        if (first != RecyclerView.NO_POSITION) {
            val v = layout.findViewByPosition(first)
            if (v != null && v.height > 0) fraction = (pages.paddingTop - v.top).toFloat() / v.height
        }
        pages.resetZoom()
        a.renderScale = 1f
        a.pageWidth = pageWidth(width)
        a.notifyItemRangeChanged(0, a.itemCount)
        if (first != RecyclerView.NO_POSITION) {
            layout.scrollToPositionWithOffset(first, -(fraction * a.pageHeight(first)).toInt())
        }
    }

    private fun showCounter() {
        val first = layout.findFirstVisibleItemPosition()
        val count = adapter?.itemCount ?: return
        counter.text = "${maxOf(first, 0) + 1} / $count"
        counter.animate().cancel()
        counter.alpha = 1f
        counter.removeCallbacks(hideCounter)
        counter.postDelayed(hideCounter, 1200)
    }

    private fun showSave() {
        if (doc == null) return
        saveButton.animate().cancel()
        saveButton.visibility = View.VISIBLE
        saveButton.alpha = 1f
        saveButton.removeCallbacks(hideSave)
        saveButton.postDelayed(hideSave, 3000)
    }

    private companion object {
        const val REQ_OPEN = 1
        const val REQ_SAVE = 2
        const val KEY_URI = "uri"
    }
}
