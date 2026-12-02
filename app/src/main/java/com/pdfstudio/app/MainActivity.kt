package com.pdfstudio.app

import android.app.AlertDialog
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.text.TextUtils
import android.text.format.Formatter
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class Tool(
    val title: String, val sub: String, val emoji: String, val c1: Int, val c2: Int,
    val action: String, val hint: String, val addLabel: String
) {
    IMG2PDF("Image to PDF", "Photos into one PDF", "\uD83D\uDDBC", 0xFF3B82F6.toInt(), 0xFF6366F1.toInt(),
        "Convert to PDF", "Pick photos, arrange the order and combine them into a single PDF.", "Add images"),
    WORD2PDF("Word to PDF", "Turn .docx into PDF", "\uD83D\uDCDD", 0xFF06B6D4.toInt(), 0xFF3B82F6.toInt(),
        "Convert to PDF", "Choose a Word (.docx) document and get a clean, shareable PDF.", "Choose Word file"),
    PDF2WORD("PDF to Word", "Edit PDF text in Word", "\uD83D\uDCC4", 0xFFF43F5E.toInt(), 0xFFF97316.toInt(),
        "Convert to Word", "Extract the text of a PDF into an editable Word document.", "Choose PDF"),
    PDF2IMG("PDF to Image", "Every page as a picture", "\uD83D\uDCF7", 0xFFF59E0B.toInt(), 0xFFEF4444.toInt(),
        "Convert to Images", "Save each page of a PDF as a high-quality image.", "Choose PDF"),
    COMPRESS("Compress PDF", "Shrink the file size", "\uD83D\uDCE6", 0xFF22C55E.toInt(), 0xFF0EA5A0.toInt(),
        "Compress PDF", "Make a PDF much smaller while keeping images sharp. Great for sending by WhatsApp or email.", "Choose PDF")
}

class MainActivity : ComponentActivity() {
    private val BG1 = 0xFF0C0F1D.toInt()
    private val BG2 = 0xFF171B30.toInt()
    private val CARD = 0xFF1B2037.toInt()
    private val STROKE = 0xFF2C3354.toInt()
    private val INPUT = 0xFF12162A.toInt()
    private val MUTE = 0xFF9AA3C7.toInt()
    private val ACC1 = 0xFF3B82F6.toInt()
    private val ACC2 = 0xFF6366F1.toInt()

    private var tool: Tool? = null
    private val selected = mutableListOf<Uri>()
    private val thumbs = HashMap<Uri, Bitmap>()
    private var optA = 0
    private var optB = 0
    private var busy = false
    private var fileBox: LinearLayout? = null
    private var resultBox: LinearLayout? = null
    private var nameIn: EditText? = null
    private var convertBtn: TextView? = null
    private var bar: ProgressBar? = null
    private var statusTv: TextView? = null

    private val backCb = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() { if (!busy) showHome() }
    }
    private val pickImages = registerForActivityResult(ActivityResultContracts.GetMultipleContents()) { l -> onPicked(l) }
    private val pickDoc = registerForActivityResult(ActivityResultContracts.OpenDocument()) { u -> if (u != null) onPicked(listOf(u)) }

    // ---------- small UI helpers ----------
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()
    private fun rr(fill: Int, stroke: Int = 0, r: Int = 16) = GradientDrawable().apply {
        setColor(fill); cornerRadius = dp(r).toFloat(); if (stroke != 0) setStroke(dp(1), stroke)
    }
    private fun grad(c1: Int, c2: Int, r: Int = 16, oval: Boolean = false) =
        GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(c1, c2)).apply {
            if (oval) { shape = GradientDrawable.OVAL } else { cornerRadius = dp(r).toFloat() }
        }
    private fun lp(w: Int, h: Int, top: Int = 0, weight: Float = 0f) =
        LinearLayout.LayoutParams(w, h, weight).apply { topMargin = dp(top) }
    private fun tv(t: String, size: Float, color: Int = Color.WHITE, bold: Boolean = false) = TextView(this).apply {
        text = t; textSize = size; setTextColor(color); if (bold) setTypeface(typeface, Typeface.BOLD)
    }
    private fun vcol(l: Int, t: Int, r: Int, b: Int) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; setPadding(dp(l), dp(t), dp(r), dp(b))
    }
    private fun page(col: View) = setContentView(ScrollView(this).apply {
        background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(BG1, BG2))
        isVerticalScrollBarEnabled = false
        addView(col)
    })
    private fun label(t: String, top: Int = 0) = tv(t.uppercase(), 12f, MUTE, true).apply {
        letterSpacing = 0.1f; layoutParams = lp(-2, -2, top)
    }
    private fun card(top: Int = 16) = vcol(18, 18, 18, 18).apply { background = rr(CARD, STROKE, 22); layoutParams = lp(-1, -2, top) }
    private fun pill(t: String, filled: Boolean, onClick: () -> Unit) = tv(t, 14f, Color.WHITE, true).apply {
        gravity = Gravity.CENTER; setPadding(dp(16), 0, dp(16), 0)
        background = if (filled) grad(ACC1, ACC2, 19) else rr(INPUT, STROKE, 19)
        layoutParams = LinearLayout.LayoutParams(-2, dp(38)).apply { marginStart = dp(8) }
        setOnClickListener { onClick() }
    }
    private fun badge(name: String, size: Int = 46): TextView {
        val n = name.lowercase()
        val (t, c) = when {
            n.endsWith(".pdf") -> "PDF" to 0xFFF43F5E.toInt()
            n.endsWith(".docx") -> "DOC" to 0xFF3B82F6.toInt()
            else -> "IMG" to 0xFFF59E0B.toInt()
        }
        return tv(t, 12f, Color.WHITE, true).apply {
            gravity = Gravity.CENTER; background = rr(c, 0, 12)
            layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
        }
    }
    private fun seg(opts: List<String>, sel: Int, on: (Int) -> Unit): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; background = rr(INPUT, STROKE, 14)
            setPadding(dp(4), dp(4), dp(4), dp(4)); layoutParams = lp(-1, -2, 8)
        }
        val tvs = mutableListOf<TextView>()
        fun paint(s: Int) {
            tvs.forEachIndexed { i, t ->
                t.background = if (i == s) grad(ACC1, ACC2, 11) else null
                t.setTextColor(if (i == s) Color.WHITE else MUTE)
            }
        }
        opts.forEachIndexed { i, o ->
            val t = tv(o, 14f, MUTE, true).apply {
                gravity = Gravity.CENTER; layoutParams = lp(0, dp(40), 0, 1f)
                setOnClickListener { paint(i); on(i) }
            }
            tvs.add(t); row.addView(t)
        }
        paint(sel)
        return row
    }
    private fun mimeOf(name: String) = when {
        name.endsWith(".pdf", true) -> "application/pdf"
        name.endsWith(".docx", true) -> Converters.DOCX
        name.endsWith(".png", true) -> "image/png"
        else -> "image/jpeg"
    }
    private fun openFile(u: Uri, name: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(u, mimeOf(name)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (e: Exception) { toast("No app found to open this file") }
    }
    private fun share(us: List<Uri>, name: String) {
        try {
            val i = if (us.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, us[0])
            else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(us))
            i.type = mimeOf(name)
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(Intent.createChooser(i, "Share"))
        } catch (e: Exception) { toast("Could not share this file") }
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        window.statusBarColor = BG1
        window.navigationBarColor = BG1
        onBackPressedDispatcher.addCallback(this, backCb)
        showHome()
    }

    // ---------- Home ----------
    private fun showHome() {
        tool = null; backCb.isEnabled = false
        selected.clear(); thumbs.clear()
        val col = vcol(20, 30, 20, 40)
        col.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(vcol(0, 0, 0, 0).apply {
                addView(tv("Welcome \uD83D\uDC4B", 14f, MUTE))
                addView(tv("PDF Studio", 32f, Color.WHITE, true))
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(ImageView(this@MainActivity).apply {
                setImageResource(R.drawable.ic_doc); setPadding(dp(13), dp(13), dp(13), dp(13))
                background = grad(ACC1, ACC2, 0, true)
            }, LinearLayout.LayoutParams(dp(52), dp(52)))
        })
        col.addView(tv("Convert images, Word and PDF files in a few taps.", 15f, MUTE).apply { layoutParams = lp(-1, -2, 10) })
        col.addView(label("Tools", 26))
        val tools = Tool.values()
        for (r in tools.indices step 2) {
            col.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; layoutParams = lp(-1, -2, 12)
                if (r + 1 < tools.size) { addView(toolCard(tools[r], 0, 6)); addView(toolCard(tools[r + 1], 6, 0)) }
                else addView(toolCard(tools[r], 0, 0))
            })
        }
        col.addView(label("Recent files", 28))
        val items = Store.list(this)
        if (items.isEmpty()) {
            col.addView(tv("Your converted files will appear here.", 14f, MUTE).apply {
                gravity = Gravity.CENTER; setPadding(dp(16), dp(28), dp(16), dp(28))
                background = rr(CARD, STROKE, 18); layoutParams = lp(-1, -2, 12)
            })
        } else items.forEach { col.addView(fileRow(it)) }
        page(col)
    }

    private fun toolCard(t: Tool, sg: Int, eg: Int) = vcol(16, 16, 16, 18).apply {
        background = rr(CARD, STROKE, 22)
        layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(sg); marginEnd = dp(eg) }
        addView(tv(t.emoji, 22f).apply {
            gravity = Gravity.CENTER; background = grad(t.c1, t.c2, 0, true)
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
        })
        addView(tv(t.title, 16f, Color.WHITE, true).apply { layoutParams = lp(-2, -2, 14) })
        addView(tv(t.sub, 12f, MUTE).apply { layoutParams = lp(-2, -2, 4) })
        setOnClickListener { openTool(t) }
    }

    private fun fileRow(item: Item) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(12), dp(12), dp(4), dp(12)); background = rr(CARD, STROKE, 18); layoutParams = lp(-1, -2, 10)
        addView(badge(item.name))
        addView(vcol(12, 0, 8, 0).apply {
            addView(tv(item.name, 15f, Color.WHITE, true).apply { setSingleLine(); ellipsize = TextUtils.TruncateAt.END })
            addView(tv(
                Formatter.formatShortFileSize(this@MainActivity, item.size) + "  \u2022  " +
                    SimpleDateFormat("dd MMM, hh:mm a", Locale.getDefault()).format(Date(item.date * 1000)), 12f, MUTE
            ).apply { layoutParams = lp(-2, -2, 3) })
        }, LinearLayout.LayoutParams(0, -2, 1f))
        addView(tv("\u22EE", 22f, MUTE, true).apply {
            gravity = Gravity.CENTER; setPadding(dp(14), dp(6), dp(14), dp(6))
            setOnClickListener { menuFor(item) }
        })
        setOnClickListener { openFile(item.uri, item.name) }
        setOnLongClickListener { menuFor(item); true }
    }
    private fun menuFor(item: Item) {
        AlertDialog.Builder(this).setTitle(item.name).setItems(arrayOf("Open", "Share", "Delete")) { _, w ->
            when (w) {
                0 -> openFile(item.uri, item.name)
                1 -> share(listOf(item.uri), item.name)
                else -> {
                    try { contentResolver.delete(item.uri, null, null) } catch (e: Exception) { toast("Could not delete") }
                    showHome()
                }
            }
        }.show()
    }

    // ---------- Tool screen ----------
    private fun openTool(t: Tool) {
        tool = t; backCb.isEnabled = true
        selected.clear(); thumbs.clear(); busy = false
        optA = if (t == Tool.COMPRESS) 1 else 0; optB = if (t == Tool.IMG2PDF) 1 else 0

        val col = vcol(20, 24, 20, 40)
        col.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(tv("\u2190", 28f).apply {
                setPadding(0, 0, dp(16), dp(4)); setOnClickListener { if (!busy) showHome() }
            })
            addView(tv(t.title, 24f, Color.WHITE, true))
        })
        col.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(18)); background = grad(t.c1, t.c2, 22); layoutParams = lp(-1, -2, 18)
            addView(tv(t.emoji, 34f))
            addView(tv(t.hint, 14f, Color.WHITE).apply { setPadding(dp(14), 0, 0, 0) }, LinearLayout.LayoutParams(0, -2, 1f))
        })
        col.addView(tv("\uFF0B  " + t.addLabel, 16f, Color.WHITE, true).apply {
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(INPUT); cornerRadius = dp(18).toFloat(); setStroke(dp(2), ACC1, dp(8).toFloat(), dp(6).toFloat())
            }
            layoutParams = lp(-1, dp(68), 16)
            setOnClickListener { pick(t) }
        })
        fileBox = vcol(0, 0, 0, 0).also { col.addView(it) }

        val opt = card()
        when (t) {
            Tool.IMG2PDF -> {
                opt.addView(label("Page size")); opt.addView(seg(listOf("A4", "Fit to image"), 0) { optA = it })
                opt.addView(label("Margin", 16)); opt.addView(seg(listOf("None", "Small", "Medium"), 1) { optB = it })
            }
            Tool.PDF2IMG -> { opt.addView(label("Image format")); opt.addView(seg(listOf("PNG", "JPG"), 0) { optA = it }) }
            Tool.WORD2PDF -> opt.addView(tv("Keeps text, headings, bold/italic, lists and tables. Pictures inside the document are skipped.", 13f, MUTE))
            Tool.COMPRESS -> {
                opt.addView(label("Compression level"))
                opt.addView(seg(listOf("Light", "Balanced", "Strong"), 1) { optA = it })
                opt.addView(tv("Light keeps the best quality \u2022 Balanced is recommended \u2022 Strong gives the smallest file. Pages are re-encoded as optimised images, so text stays sharp but can no longer be selected.", 13f, MUTE).apply { layoutParams = lp(-2, -2, 10) })
            }
            Tool.PDF2WORD -> opt.addView(tv("Text is extracted page by page. Scanned pages are read with built-in OCR, fully offline.", 13f, MUTE))
        }
        opt.addView(label("Output name", 16))
        nameIn = EditText(this).apply {
            setSingleLine(); inputType = InputType.TYPE_CLASS_TEXT; textSize = 17f
            setTextColor(Color.WHITE); setHintTextColor(0xFF6F7899.toInt()); hint = "File name"
            setPadding(dp(16), 0, dp(16), 0); background = rr(INPUT, STROKE, 14)
            layoutParams = lp(-1, dp(52), 8)
        }
        opt.addView(nameIn)
        col.addView(opt)

        convertBtn = tv(t.action, 18f, Color.WHITE, true).apply {
            gravity = Gravity.CENTER; background = grad(t.c1, t.c2, 18); alpha = 0.4f
            layoutParams = lp(-1, dp(60), 20); setOnClickListener { convert() }
        }
        col.addView(convertBtn)
        bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100; visibility = View.GONE; progressTintList = ColorStateList.valueOf(ACC1)
            layoutParams = lp(-1, dp(8), 14)
        }
        col.addView(bar)
        statusTv = tv("", 13f, MUTE).apply { gravity = Gravity.CENTER; layoutParams = lp(-1, -2, 8) }
        col.addView(statusTv)
        resultBox = vcol(0, 0, 0, 0).also { col.addView(it) }
        page(col)
    }

    private fun pick(t: Tool) {
        if (busy) return
        when (t) {
            Tool.IMG2PDF -> pickImages.launch("image/*")
            Tool.WORD2PDF -> pickDoc.launch(arrayOf(Converters.DOCX, "application/octet-stream"))
            else -> pickDoc.launch(arrayOf("application/pdf"))
        }
    }

    private fun onPicked(list: List<Uri>) {
        val t = tool ?: return
        if (list.isEmpty()) return
        if (t == Tool.IMG2PDF) {
            selected.addAll(list.filter { !selected.contains(it) })
            if (nameIn?.text.isNullOrBlank()) nameIn?.setText("Images_" + SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date()))
        } else {
            val nm = Store.displayName(this, list[0])
            if (t == Tool.WORD2PDF && !nm.lowercase().endsWith(".docx")) { toast("Please choose a .docx file (older .doc files are not supported)"); return }
            selected.clear(); selected.add(list[0])
            nameIn?.setText(nm.substringBeforeLast('.') + if (t == Tool.COMPRESS) "_compressed" else "")
        }
        resultBox?.removeAllViews(); statusTv?.text = ""
        renderFiles()
    }

    private fun renderFiles() {
        val box = fileBox ?: return
        box.removeAllViews()
        val t = tool ?: return
        selected.forEachIndexed { i, u ->
            val name = Store.displayName(this, u)
            box.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(10), dp(6), dp(10)); background = rr(CARD, STROKE, 16); layoutParams = lp(-1, -2, 10)
                if (t == Tool.IMG2PDF) {
                    val bmp = thumbs.getOrPut(u) { Converters.loadBitmap(this@MainActivity, u, 220) ?: Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888) }
                    addView(ImageView(this@MainActivity).apply {
                        setImageBitmap(bmp); scaleType = ImageView.ScaleType.CENTER_CROP
                        background = rr(INPUT, 0, 10); outlineProvider = ViewOutlineProvider.BACKGROUND; clipToOutline = true
                    }, LinearLayout.LayoutParams(dp(54), dp(54)))
                } else addView(badge(name, 54))
                addView(vcol(12, 0, 8, 0).apply {
                    addView(tv(name, 14f, Color.WHITE, true).apply { setSingleLine(); ellipsize = TextUtils.TruncateAt.END })
                    if (t == Tool.IMG2PDF) addView(tv("Page ${i + 1}", 12f, MUTE).apply { layoutParams = lp(-2, -2, 2) })
                }, LinearLayout.LayoutParams(0, -2, 1f))
                fun act(s: String, c: Int, f: () -> Unit) = addView(tv(s, 18f, c, true).apply {
                    gravity = Gravity.CENTER; setPadding(dp(10), dp(6), dp(10), dp(6)); setOnClickListener { f() }
                })
                if (t == Tool.IMG2PDF && i > 0) act("\u25B2", MUTE) { selected.add(i - 1, selected.removeAt(i)); renderFiles() }
                if (t == Tool.IMG2PDF && i < selected.size - 1) act("\u25BC", MUTE) { selected.add(i + 1, selected.removeAt(i)); renderFiles() }
                act("\u2715", 0xFFFF7B7B.toInt()) { selected.removeAt(i); renderFiles() }
            })
        }
        convertBtn?.alpha = if (selected.isEmpty()) 0.4f else 1f
    }

    private fun convert() {
        val t = tool ?: return
        if (busy) return
        if (selected.isEmpty()) { toast("Add a file first"); return }
        val name = (nameIn?.text?.toString() ?: "").trim().ifEmpty { "Converted" }.replace(Regex("[\\\\/:*?\"<>|]"), "_")
        val files = selected.toList()
        val a = optA
        val b = optB
        busy = true
        resultBox?.removeAllViews()
        bar?.visibility = View.VISIBLE; bar?.progress = 0
        statusTv?.setTextColor(MUTE); statusTv?.text = "Working\u2026"
        convertBtn?.alpha = 0.5f
        val prog: (Int, Int) -> Unit = { d, n ->
            runOnUiThread {
                bar?.progress = if (n == 0) 0 else d * 100 / n
                statusTv?.text = "Processing ${d + 1} of $n"
            }
        }
        Thread {
            try {
                var note: String? = null
                val out: List<Uri> = when (t) {
                    Tool.IMG2PDF -> listOf(Converters.imagesToPdf(this, files, a == 0, intArrayOf(0, 24, 48)[b], name, prog))
                    Tool.WORD2PDF -> listOf(Converters.docxToPdf(this, files[0], name, prog))
                    Tool.PDF2WORD -> listOf(Converters.pdfToDocx(this, files[0], name, prog))
                    Tool.PDF2IMG -> Converters.pdfToImages(this, files[0], a == 0, name, prog)
                    Tool.COMPRESS -> {
                        val r = Converters.compressPdf(this, files[0], a, name, prog)
                        val pct = 100 - (r.third * 100 / r.second).toInt()
                        note = "Reduced from " + Formatter.formatShortFileSize(this, r.second) + " to " +
                            Formatter.formatShortFileSize(this, r.third) + "  (" + pct + "% smaller)"
                        listOf(r.first)
                    }
                }
                val note2 = note
                runOnUiThread { done(out, note2) }
            } catch (e: Throwable) {
                runOnUiThread { fail(e) }
            }
        }.start()
    }

    private fun fail(e: Throwable) {
        busy = false
        bar?.visibility = View.GONE
        convertBtn?.alpha = 1f
        val m = if (e is SecurityException || (e.message ?: "").contains("password", true)) "This PDF is password protected."
        else e.message ?: e.javaClass.simpleName
        statusTv?.setTextColor(0xFFFF7B7B.toInt())
        statusTv?.text = "Could not convert: $m"
    }

    private fun done(out: List<Uri>, note: String? = null) {
        busy = false
        bar?.visibility = View.GONE
        convertBtn?.alpha = 1f
        statusTv?.text = ""
        val box = resultBox ?: return
        val first = Store.displayName(this, out[0])
        box.addView(card(18).apply {
            background = rr(0xFF12301F.toInt(), 0xFF1F7A45.toInt(), 22)
            addView(tv("\u2713  Done! Saved to Downloads/PDF Studio", 15f, 0xFF4ADE80.toInt(), true))
            if (note != null) addView(tv(note, 15f, 0xFF86EFAC.toInt(), true).apply { layoutParams = lp(-2, -2, 8) })
            if (out.size == 1) {
                addView(tv(first, 14f, Color.WHITE).apply { layoutParams = lp(-2, -2, 8) })
            } else addView(tv("${out.size} images created", 14f, Color.WHITE).apply { layoutParams = lp(-2, -2, 8) })
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL; layoutParams = lp(-1, -2, 14)
                addView(pill("Open", true) { openFile(out[0], first) })
                addView(pill(if (out.size > 1) "Share all" else "Share", false) { share(out, first) })
            })
        })
        toast("Conversion complete")
    }
}
