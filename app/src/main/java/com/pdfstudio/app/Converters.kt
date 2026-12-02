package com.pdfstudio.app

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.AbsoluteSizeSpan
import android.text.style.StyleSpan
import android.util.Xml
import androidx.exifinterface.media.ExifInterface
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import org.xmlpull.v1.XmlPullParser
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.math.min

data class Item(val uri: Uri, val name: String, val size: Long, val date: Long)

object Store {
    const val DIR = "PDF Studio"
    private val REL = Environment.DIRECTORY_DOWNLOADS + "/" + DIR

    fun create(ctx: Context, name: String, mime: String): Pair<Uri, OutputStream> {
        val v = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.RELATIVE_PATH, REL)
        }
        val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v)
            ?: error("Could not create the output file")
        val os = ctx.contentResolver.openOutputStream(uri) ?: error("Could not write the output file")
        return uri to os
    }

    fun list(ctx: Context): List<Item> {
        val out = mutableListOf<Item>()
        try {
            ctx.contentResolver.query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                arrayOf(
                    MediaStore.Downloads._ID, MediaStore.Downloads.DISPLAY_NAME,
                    MediaStore.Downloads.SIZE, MediaStore.Downloads.DATE_MODIFIED
                ),
                MediaStore.Downloads.RELATIVE_PATH + " LIKE ?", arrayOf("$REL%"),
                MediaStore.Downloads.DATE_MODIFIED + " DESC"
            )?.use { c ->
                while (c.moveToNext() && out.size < 60) {
                    out.add(
                        Item(
                            ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, c.getLong(0)),
                            c.getString(1) ?: "file", c.getLong(2), c.getLong(3)
                        )
                    )
                }
            }
        } catch (e: Exception) { }
        return out
    }

    fun displayName(ctx: Context, uri: Uri): String {
        try {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) return it.getString(0) ?: "file"
            }
        } catch (e: Exception) { }
        return uri.lastPathSegment ?: "file"
    }
}

object Converters {
    const val DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"

    // ---------- Images ----------
    fun loadBitmap(ctx: Context, u: Uri, max: Int): Bitmap? {
        val cr = ctx.contentResolver
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        cr.openInputStream(u)?.use { BitmapFactory.decodeStream(it, null, o) }
        var s = 1
        while (maxOf(o.outWidth, o.outHeight) / s > max) s *= 2
        val o2 = BitmapFactory.Options().apply { inSampleSize = s }
        val bmp = cr.openInputStream(u)?.use { BitmapFactory.decodeStream(it, null, o2) } ?: return null
        val deg = try {
            cr.openInputStream(u)?.use {
                when (ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                    else -> 0f
                }
            } ?: 0f
        } catch (e: Exception) { 0f }
        if (deg == 0f) return bmp
        val m = Matrix().apply { postRotate(deg) }
        return Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
    }

    fun imagesToPdf(ctx: Context, uris: List<Uri>, a4: Boolean, margin: Int, name: String, prog: (Int, Int) -> Unit): Uri {
        val (uri, os) = Store.create(ctx, "$name.pdf", "application/pdf")
        val bos = BufferedOutputStream(os)
        val wr = JpegPdfWriter(bos)
        var n = 0
        try {
            uris.forEachIndexed { i, u ->
                prog(i, uris.size)
                val bmp = loadBitmap(ctx, u, 2600) ?: return@forEachIndexed
                val land = bmp.width > bmp.height
                val pw: Int
                val ph: Int
                if (a4) { pw = if (land) 842 else 595; ph = if (land) 595 else 842 } else { pw = bmp.width; ph = bmp.height }
                val m = if (a4) margin.toFloat() else 0f
                val sc = min((pw - 2 * m) / bmp.width, (ph - 2 * m) / bmp.height)
                val w = bmp.width * sc
                val h = bmp.height * sc
                val l = (pw - w) / 2f
                val t = (ph - h) / 2f
                wr.addImagePage(pw, ph, toJpeg(bmp, 90), bmp.width, bmp.height, l, ph - t - h, w, h)
                n++
                bmp.recycle()
            }
            if (n == 0) error("None of the selected images could be read")
            wr.finish()
            bos.close()
        } catch (e: Throwable) {
            try { bos.close() } catch (x: Exception) { }
            try { ctx.contentResolver.delete(uri, null, null) } catch (x: Exception) { }
            throw e
        }
        return uri
    }

    private fun toJpeg(bmp: Bitmap, q: Int): ByteArray {
        var src = bmp
        if (bmp.hasAlpha()) {
            src = Bitmap.createBitmap(bmp.width, bmp.height, Bitmap.Config.ARGB_8888)
            val c = Canvas(src)
            c.drawColor(Color.WHITE)
            c.drawBitmap(bmp, 0f, 0f, null)
        }
        val b = ByteArrayOutputStream()
        src.compress(Bitmap.CompressFormat.JPEG, q, b)
        if (src !== bmp) src.recycle()
        return b.toByteArray()
    }

    // ---------- Compress PDF ----------
    fun compressPdf(ctx: Context, uri: Uri, level: Int, name: String, prog: (Int, Int) -> Unit): Triple<Uri, Long, Long> {
        val dpi = intArrayOf(150, 120, 96)[level]
        val q = intArrayOf(85, 72, 58)[level]
        val pfd = ctx.contentResolver.openFileDescriptor(uri, "r") ?: error("Cannot open this PDF")
        val before = pfd.statSize
        val (out, os) = Store.create(ctx, "$name.pdf", "application/pdf")
        val bos = BufferedOutputStream(os)
        val wr = JpegPdfWriter(bos)
        try {
            val r = PdfRenderer(pfd)
            try {
                for (i in 0 until r.pageCount) {
                    prog(i, r.pageCount)
                    val pg = r.openPage(i)
                    try {
                        val sc = min(dpi / 72f, 3000f / maxOf(pg.width, pg.height))
                        val bmp = Bitmap.createBitmap(
                            maxOf(1, (pg.width * sc).toInt()), maxOf(1, (pg.height * sc).toInt()), Bitmap.Config.ARGB_8888
                        )
                        bmp.eraseColor(Color.WHITE)
                        pg.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        bmp.setHasAlpha(false)
                        wr.addImagePage(pg.width, pg.height, toJpeg(bmp, q), bmp.width, bmp.height,
                            0f, 0f, pg.width.toFloat(), pg.height.toFloat())
                        bmp.recycle()
                    } finally { pg.close() }
                }
            } finally { r.close() }
            wr.finish()
            bos.close()
            val after = wr.size
            if (after >= before) error("This PDF is already well optimised, so compressing would not make it smaller.")
            return Triple(out, before, after)
        } catch (e: Throwable) {
            try { bos.close() } catch (x: Exception) { }
            try { ctx.contentResolver.delete(out, null, null) } catch (x: Exception) { }
            throw e
        } finally { pfd.close() }
    }

    // ---------- PDF -> Images ----------
    fun pdfToImages(ctx: Context, uri: Uri, png: Boolean, name: String, prog: (Int, Int) -> Unit): List<Uri> {
        val out = mutableListOf<Uri>()
        val pfd = ctx.contentResolver.openFileDescriptor(uri, "r") ?: error("Cannot open this PDF")
        try {
            val r = PdfRenderer(pfd)
            try {
                for (i in 0 until r.pageCount) {
                    prog(i, r.pageCount)
                    val pg = r.openPage(i)
                    try {
                        val sc = min(2.5f, 3200f / maxOf(pg.width, pg.height))
                        val bmp = Bitmap.createBitmap((pg.width * sc).toInt(), (pg.height * sc).toInt(), Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(Color.WHITE)
                        pg.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        val ext = if (png) "png" else "jpg"
                        val (u, os) = Store.create(ctx, "$name-page${i + 1}.$ext", if (png) "image/png" else "image/jpeg")
                        os.use { bmp.compress(if (png) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 92, it) }
                        bmp.recycle()
                        out.add(u)
                    } finally { pg.close() }
                }
            } finally { r.close() }
        } finally { pfd.close() }
        return out
    }

    // ---------- PDF -> Word ----------
    private fun ocrPage(ctx: Context, uri: Uri, idx: Int, rec: TextRecognizer): String {
        val pfd = ctx.contentResolver.openFileDescriptor(uri, "r") ?: return ""
        try {
            val r = PdfRenderer(pfd)
            try {
                val pg = r.openPage(idx)
                try {
                    val sc = min(3f, 2400f / maxOf(pg.width, pg.height))
                    val bmp = Bitmap.createBitmap((pg.width * sc).toInt(), (pg.height * sc).toInt(), Bitmap.Config.ARGB_8888)
                    bmp.eraseColor(Color.WHITE)
                    pg.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    val res = Tasks.await(rec.process(InputImage.fromBitmap(bmp, 0)))
                    bmp.recycle()
                    return res.text
                } finally { pg.close() }
            } finally { r.close() }
        } finally { pfd.close() }
    }

    private fun esc(s: String) = s.replace(Regex("[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F]"), "")
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    fun pdfToDocx(ctx: Context, uri: Uri, name: String, prog: (Int, Int) -> Unit): Uri {
        PDFBoxResourceLoader.init(ctx.applicationContext)
        val pd = (ctx.contentResolver.openInputStream(uri) ?: error("Cannot open this PDF")).use { PDDocument.load(it) }
        val pages = mutableListOf<String>()
        try {
            val n = pd.numberOfPages
            val st = PDFTextStripper()
            st.sortByPosition = true
            var rec: TextRecognizer? = null
            for (i in 1..n) {
                prog(i - 1, n)
                st.startPage = i
                st.endPage = i
                var t = st.getText(pd)
                if (t.trim().length < 8) {
                    if (rec == null) rec = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
                    t = ocrPage(ctx, uri, i - 1, rec)
                }
                pages.add(t)
            }
        } finally { pd.close() }

        val sb = StringBuilder()
        pages.forEachIndexed { idx, t ->
            if (idx > 0) sb.append("<w:p><w:r><w:br w:type=\"page\"/></w:r></w:p>")
            t.replace("\r", "").trimEnd().split("\n").forEach { line ->
                val clean = esc(line.trimEnd())
                sb.append("<w:p><w:pPr><w:spacing w:after=\"60\"/></w:pPr>")
                if (clean.isNotEmpty()) {
                    sb.append("<w:r><w:rPr><w:rFonts w:ascii=\"Calibri\" w:hAnsi=\"Calibri\"/><w:sz w:val=\"22\"/></w:rPr>")
                    sb.append("<w:t xml:space=\"preserve\">").append(clean).append("</w:t></w:r>")
                }
                sb.append("</w:p>")
            }
        }
        val hdr = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
        val body = hdr + "<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\"><w:body>" + sb +
            "<w:sectPr><w:pgSz w:w=\"11906\" w:h=\"16838\"/><w:pgMar w:top=\"1134\" w:right=\"1134\" w:bottom=\"1134\" w:left=\"1134\" w:header=\"708\" w:footer=\"708\" w:gutter=\"0\"/></w:sectPr></w:body></w:document>"
        val types = hdr + "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">" +
            "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>" +
            "<Default Extension=\"xml\" ContentType=\"application/xml\"/>" +
            "<Override PartName=\"/word/document.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/></Types>"
        val rels = hdr + "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
            "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"word/document.xml\"/></Relationships>"
        val (u, os) = Store.create(ctx, "$name.docx", DOCX)
        ZipOutputStream(os).use { z ->
            for ((n, s) in listOf("[Content_Types].xml" to types, "_rels/.rels" to rels, "word/document.xml" to body)) {
                z.putNextEntry(ZipEntry(n)); z.write(s.toByteArray(Charsets.UTF_8)); z.closeEntry()
            }
        }
        return u
    }

    // ---------- Word -> PDF ----------
    private class Run(val t: String, val b: Boolean, val i: Boolean, val sz: Float)
    private class Para(val runs: MutableList<Run> = mutableListOf(), var head: Int = 0, var align: Int = 0, var bullet: Boolean = false)

    private fun parseDocx(ctx: Context, uri: Uri): List<Para> {
        val out = mutableListOf<Para>()
        val ins = ctx.contentResolver.openInputStream(uri) ?: error("Cannot open this file")
        ins.use {
            val z = ZipInputStream(it)
            var e = z.nextEntry
            while (e != null && e.name != "word/document.xml") e = z.nextEntry
            if (e == null) error("This is not a valid .docx file")
            val p = Xml.newPullParser()
            p.setInput(z, "UTF-8")
            var cur: Para? = null
            var bold = false
            var ital = false
            var size = 11f
            var tbl = 0
            val row = mutableListOf<String>()
            val cell = StringBuilder()
            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG) {
                    val v = p.getAttributeValue(null, "w:val") ?: p.getAttributeValue(null, "val")
                    when (p.name.substringAfter(':')) {
                        "p" -> { cur = Para() }
                        "pStyle" -> {
                            val s = v ?: ""
                            cur?.head = when {
                                s.startsWith("Heading1") || s == "Title" -> 1
                                s.startsWith("Heading2") -> 2
                                s.startsWith("Heading") -> 3
                                else -> 0
                            }
                        }
                        "jc" -> { cur?.align = when (v) { "center" -> 1; "right", "end" -> 2; else -> 0 } }
                        "numPr" -> { cur?.bullet = true }
                        "r" -> { bold = false; ital = false; size = 11f }
                        "b" -> { bold = v != "0" && v != "false" }
                        "i" -> { ital = v != "0" && v != "false" }
                        "sz" -> { size = (v?.toFloatOrNull() ?: 22f) / 2f }
                        "tab" -> { cur?.runs?.add(Run("\t", bold, ital, size)) }
                        "br" -> { cur?.runs?.add(Run("\n", bold, ital, size)) }
                        "t" -> {
                            val s = p.nextText()
                            if (tbl > 0) cell.append(s) else cur?.runs?.add(Run(s, bold, ital, size))
                        }
                        "tbl" -> { tbl++ }
                        "tr" -> { row.clear() }
                        "tc" -> { cell.setLength(0) }
                    }
                } else if (ev == XmlPullParser.END_TAG) {
                    when (p.name.substringAfter(':')) {
                        "p" -> {
                            if (tbl == 0) { cur?.let { c -> out.add(c) } } else cell.append(' ')
                            cur = null
                        }
                        "tc" -> { row.add(cell.toString().trim()) }
                        "tr" -> { out.add(Para(mutableListOf(Run(row.joinToString("   |   "), false, false, 11f)))) }
                        "tbl" -> { tbl-- }
                    }
                }
                ev = p.next()
            }
        }
        return out
    }

    fun docxToPdf(ctx: Context, uri: Uri, name: String, prog: (Int, Int) -> Unit): Uri {
        val paras = parseDocx(ctx, uri)
        if (paras.none { p -> p.runs.any { r -> r.t.isNotBlank() } }) error("No readable text found in this document")
        val W = 595
        val H = 842
        val M = 56
        val doc = PdfDocument()
        var pageNo = 1
        var page = doc.startPage(PdfDocument.PageInfo.Builder(W, H, pageNo).create())
        var y = M.toFloat()
        val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 11f }

        fun ensure(h: Float) {
            if (y + h > H - M) {
                doc.finishPage(page)
                pageNo++
                page = doc.startPage(PdfDocument.PageInfo.Builder(W, H, pageNo).create())
                y = M.toFloat()
            }
        }

        paras.forEachIndexed { idx, p ->
            if (idx % 40 == 0) prog(idx, paras.size)
            val sb = SpannableStringBuilder()
            if (p.bullet) sb.append("•  ")
            for (r in p.runs) {
                val s = sb.length
                sb.append(r.t)
                if (sb.length == s) continue
                val bd = r.b || p.head > 0
                val style = when { bd && r.i -> Typeface.BOLD_ITALIC; bd -> Typeface.BOLD; r.i -> Typeface.ITALIC; else -> Typeface.NORMAL }
                if (style != Typeface.NORMAL) sb.setSpan(StyleSpan(style), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                val size = when (p.head) { 1 -> 22f; 2 -> 17f; 3 -> 14f; else -> r.sz }
                if (size != 11f) sb.setSpan(AbsoluteSizeSpan(size.toInt(), false), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (sb.isBlank()) { ensure(10f); y += 10f; return@forEachIndexed }
            val al = when (p.align) { 1 -> Layout.Alignment.ALIGN_CENTER; 2 -> Layout.Alignment.ALIGN_OPPOSITE; else -> Layout.Alignment.ALIGN_NORMAL }
            val lay = StaticLayout.Builder.obtain(sb, 0, sb.length, tp, W - 2 * M).setAlignment(al).setLineSpacing(2f, 1f).build()
            for (i in 0 until lay.lineCount) {
                val top = lay.getLineTop(i)
                val bot = lay.getLineBottom(i)
                ensure((bot - top).toFloat())
                val c = page.canvas
                c.save()
                c.translate(M.toFloat(), y - top)
                c.clipRect(0f, top.toFloat(), (W - 2 * M).toFloat(), bot.toFloat())
                lay.draw(c)
                c.restore()
                y += (bot - top)
            }
            y += if (p.head > 0) 10f else 6f
        }
        doc.finishPage(page)
        val (u, os) = Store.create(ctx, "$name.pdf", "application/pdf")
        os.use { doc.writeTo(it) }
        doc.close()
        return u
    }
}

/** Minimal PDF writer that embeds JPEG data directly (DCTDecode) so files stay small. */
class JpegPdfWriter(private val os: OutputStream) {
    var size = 0L
        private set
    private val offs = HashMap<Int, Long>()
    private val kids = ArrayList<Int>()
    private var next = 3

    private fun wb(b: ByteArray) { os.write(b); size += b.size }
    private fun ws(s: String) { wb(s.toByteArray(Charsets.ISO_8859_1)) }
    private fun start(id: Int) { offs[id] = size; ws("$id 0 obj\n") }
    private fun f(v: Float) = String.format(java.util.Locale.US, "%.2f", v)

    init { ws("%PDF-1.4\n") }

    fun addImagePage(pw: Int, ph: Int, jpeg: ByteArray, iw: Int, ih: Int, x: Float, y: Float, wd: Float, ht: Float) {
        val img = next++
        val cont = next++
        val pg = next++
        start(img)
        ws("<< /Type /XObject /Subtype /Image /Width $iw /Height $ih /ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /DCTDecode /Length ${jpeg.size} >>\nstream\n")
        wb(jpeg)
        ws("\nendstream\nendobj\n")
        val c = "q ${f(wd)} 0 0 ${f(ht)} ${f(x)} ${f(y)} cm /Im0 Do Q"
        start(cont)
        ws("<< /Length ${c.length} >>\nstream\n$c\nendstream\nendobj\n")
        start(pg)
        ws("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 $pw $ph] /Resources << /XObject << /Im0 $img 0 R >> >> /Contents $cont 0 R >>\nendobj\n")
        kids.add(pg)
    }

    fun finish() {
        start(2)
        ws("<< /Type /Pages /Kids [" + kids.joinToString(" ") { "$it 0 R" } + "] /Count ${kids.size} >>\nendobj\n")
        start(1)
        ws("<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")
        val xr = size
        ws("xref\n0 $next\n0000000000 65535 f \n")
        for (id in 1 until next) ws(String.format(java.util.Locale.US, "%010d 00000 n \n", offs[id] ?: 0L))
        ws("trailer\n<< /Size $next /Root 1 0 R >>\nstartxref\n$xr\n%%EOF\n")
        os.flush()
    }
}
