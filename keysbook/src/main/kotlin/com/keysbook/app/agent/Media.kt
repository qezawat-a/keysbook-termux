package com.keysbook.app.agent

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Base64
import java.io.ByteArrayOutputStream

/**
 * Turns videos and PDFs into images any vision model can read:
 * a video becomes evenly spaced frames, a PDF becomes page renders.
 */
object Media {

    class Extract(val images: List<String>, val note: String)

    fun toDataUrl(bmp: Bitmap, max: Int = 1024, quality: Int = 80): String {
        val scale = minOf(1f, max.toFloat() / maxOf(bmp.width, bmp.height))
        val b = if (scale < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt().coerceAtLeast(1),
            (bmp.height * scale).toInt().coerceAtLeast(1), true) else bmp
        val out = ByteArrayOutputStream()
        b.compress(Bitmap.CompressFormat.JPEG, quality, out)
        return "data:image/jpeg;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    fun videoFrames(context: Context, uri: Uri, name: String, maxFrames: Int = 8): Extract {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(context, uri)
            val durMs = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH) ?: "?"
            val h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT) ?: "?"
            val n = when {
                durMs <= 0 -> 1
                durMs < 4_000 -> 3
                else -> maxFrames
            }
            val frames = mutableListOf<String>()
            val times = mutableListOf<String>()
            for (i in 0 until n) {
                val tMs = if (n == 1) 0L else durMs * (2 * i + 1) / (2 * n)
                val bmp = r.getFrameAtTime(tMs * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: continue
                frames.add(toDataUrl(bmp, max = 768, quality = 75))
                times.add(String.format("%.1fs", tMs / 1000.0))
            }
            val note = "[Attached video: $name, ${"%.1f".format(durMs / 1000.0)}s, ${w}x$h. " +
                "${frames.size} frames sampled at ${times.joinToString(", ")} are attached as images in order.]"
            return Extract(frames, note)
        } finally {
            try { r.release() } catch (_: Throwable) {}
        }
    }

    fun pdfPages(context: Context, uri: Uri, name: String, maxPages: Int = 8): Extract {
        val pfd = context.contentResolver.openFileDescriptor(uri, "r") ?: error("cannot open PDF")
        pfd.use {
            PdfRenderer(it).use { pdf ->
                val count = pdf.pageCount
                val n = minOf(count, maxPages)
                val pages = mutableListOf<String>()
                for (i in 0 until n) {
                    pdf.openPage(i).use { page ->
                        val scale = 1400f / maxOf(page.width, page.height)
                        val bmp = Bitmap.createBitmap((page.width * scale).toInt(), (page.height * scale).toInt(),
                            Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(Color.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        pages.add(toDataUrl(bmp, max = 1400, quality = 85))
                    }
                }
                val more = if (count > n) " (first $n of $count pages)" else ""
                return Extract(pages, "[Attached PDF: $name, $count pages$more, attached as page images in order.]")
            }
        }
    }
}
