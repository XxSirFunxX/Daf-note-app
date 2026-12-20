package com.example.io

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.pdf.PdfDocument
import android.net.Uri
import androidx.core.content.FileProvider
import com.example.model.PaperSize
import com.example.model.ScorePage
import com.example.model.ScoreProject
import com.example.model.ScoreSymbol
import com.example.render.ScoreRenderer
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream

object ScoreExporter {

    const val EXTENSION_DAFNT = "dafnt"
    const val EXTENSION_LEGACY = "chaharkhat"

    /**
     * Converts a ScoreProject into a structured JSON string.
     */
    fun projectToJson(project: ScoreProject): String {
        val root = JSONObject()
        root.put("version", 2)
        root.put("format", "DAFNT")
        root.put("id", project.id)
        root.put("title", project.title)
        root.put("author", project.author)
        root.put("createdAt", project.createdAt)
        root.put("updatedAt", project.updatedAt)
        root.put("folderId", project.folderId ?: "")
        root.put("folderName", project.folderName ?: "")
        root.put("activePageIndex", project.activePageIndex)

        val pagesArray = JSONArray()
        for (page in project.pages) {
            val pageObj = JSONObject()
            pageObj.put("id", page.id)
            pageObj.put("pageNumber", page.pageNumber)
            pageObj.put("title", page.title)
            pageObj.put("subtitle", page.subtitle)
            pageObj.put("lessonNumber", page.lessonNumber)
            pageObj.put("paperSize", page.paperSize.name)
            pageObj.put("stavesCount", page.stavesCount)
            pageObj.put("lineSpacing", page.lineSpacing.toDouble())
            pageObj.put("line4SpacingRatio", page.line4SpacingRatio.toDouble())
            pageObj.put("marginTop", page.marginTop.toDouble())
            pageObj.put("marginBottom", page.marginBottom.toDouble())
            pageObj.put("marginLeft", page.marginLeft.toDouble())
            pageObj.put("marginRight", page.marginRight.toDouble())
            if (page.staffMeters.isNotEmpty()) {
                pageObj.put("staffMeters", JSONArray(page.staffMeters))
            }

            val symbolsArray = JSONArray()
            for (sym in page.symbols) {
                val symObj = JSONObject()
                symObj.put("id", sym.id)
                symObj.put("type", sym.type.name)
                symObj.put("category", sym.category.name)
                symObj.put("name", sym.name)
                symObj.put("x", sym.x.toDouble())
                symObj.put("y", sym.y.toDouble())
                symObj.put("scale", sym.scale.toDouble())
                symObj.put("rotation", sym.rotation.toDouble())
                symObj.put("isStemUp", sym.isStemUp)
                symObj.put("isRingSound", sym.isRingSound)
                symObj.put("textValue", sym.textValue ?: "")
                symObj.put("customData", sym.customData ?: "")
                symObj.put("colorHex", sym.colorHex)
                val imgPath = sym.imagePath
                symObj.put("imagePath", imgPath ?: "")
                if (!imgPath.isNullOrBlank()) {
                    try {
                        val imgFile = File(imgPath)
                        if (imgFile.exists() && imgFile.isFile && imgFile.length() <= 5 * 1024 * 1024) {
                            val bytes = imgFile.readBytes()
                            val b64 = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
                            symObj.put("imageBase64", b64)
                        }
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }
                }
                symObj.put("durationValue", sym.durationValue ?: "")
                if (sym.rhythmStaff != null && sym.rhythmMeasure != null && sym.rhythmGroup != null) {
                    symObj.put("rhythmStaff", sym.rhythmStaff)
                    symObj.put("rhythmMeasure", sym.rhythmMeasure)
                    symObj.put("rhythmGroup", sym.rhythmGroup)
                }
                symbolsArray.put(symObj)
            }
            pageObj.put("symbols", symbolsArray)
            pagesArray.put(pageObj)
        }
        root.put("pages", pagesArray)

        return root.toString(2)
    }

    fun sanitizeFileName(rawName: String, fallback: String = "daf_score"): String {
        val sanitized = rawName
            .replace(Regex("[\\\\/:*?\"<>|\\x00-\\x1F]"), "_")
            .replace(Regex("\\s+"), "_")
            .trim('.', '_', ' ')
            .take(64)
        return if (sanitized.isBlank()) fallback else sanitized
    }

    fun cleanupOldExports(context: Context) {
        try {
            val exportDir = File(context.cacheDir, "exports")
            if (exportDir.exists() && exportDir.isDirectory) {
                val now = System.currentTimeMillis()
                val oneDayMs = 24 * 60 * 60 * 1000L
                exportDir.listFiles()?.forEach { file ->
                    if (now - file.lastModified() > oneDayMs) {
                        file.delete()
                    }
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    /**
     * Exports the project as a downloadable .dafnt file in cache.
     */
    fun exportProjectFile(context: Context, project: ScoreProject): File {
        cleanupOldExports(context)
        val exportDir = File(context.cacheDir, "exports").apply { mkdirs() }
        val safeTitle = sanitizeFileName(project.title, "daf_project")
        val fileName = "$safeTitle.$EXTENSION_DAFNT"
        val file = File(exportDir, fileName)
        file.writeText(projectToJson(project))
        return file
    }

    /**
     * Writes the project JSON directly to a user-selected URI (Storage Access Framework).
     */
    fun writeProjectToUri(context: Context, uri: Uri, project: ScoreProject): Boolean {
        return try {
            val json = projectToJson(project)
            context.contentResolver.openOutputStream(uri)?.use { out ->
                out.bufferedWriter(Charsets.UTF_8).use { it.write(json) }
            }
            true
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    /**
     * Exports all pages of a project to a standard multi-page PDF document in cache.
     */
    fun exportToPdf(context: Context, project: ScoreProject): File {
        cleanupOldExports(context)
        val exportDir = File(context.cacheDir, "exports").apply { mkdirs() }
        val safeTitle = sanitizeFileName(project.title, "daf_score")
        val fileName = "score_${safeTitle}_${System.currentTimeMillis()}.pdf"
        val pdfFile = File(exportDir, fileName)

        val document = PdfDocument()
        try {
            for ((index, page) in project.pages.withIndex()) {
                val pdfWidth = page.paperSize.pdfWidthPt
                val pdfHeight = page.paperSize.pdfHeightPt

                val pageInfo = PdfDocument.PageInfo.Builder(pdfWidth, pdfHeight, index + 1).create()
                val pdfPage = document.startPage(pageInfo)

                val scaleX = pdfWidth.toFloat() / page.paperSize.widthPt
                val scaleY = pdfHeight.toFloat() / page.paperSize.heightPt
                pdfPage.canvas.save()
                pdfPage.canvas.scale(scaleX, scaleY)

                ScoreRenderer.drawPage(
                    canvas = pdfPage.canvas,
                    page = page,
                    selectedSymbolIds = emptySet(),
                    showGuides = false,
                    highlightLine4 = false
                )
                pdfPage.canvas.restore()

                document.finishPage(pdfPage)
            }

            FileOutputStream(pdfFile).use { out ->
                document.writeTo(out)
            }
            return pdfFile
        } finally {
            document.close()
        }
    }

    /**
     * Writes PDF directly to a user-selected destination URI.
     */
    fun writePdfToUri(context: Context, uri: Uri, project: ScoreProject): Boolean {
        val document = PdfDocument()
        return try {
            for ((index, page) in project.pages.withIndex()) {
                val pdfWidth = page.paperSize.pdfWidthPt
                val pdfHeight = page.paperSize.pdfHeightPt

                val pageInfo = PdfDocument.PageInfo.Builder(pdfWidth, pdfHeight, index + 1).create()
                val pdfPage = document.startPage(pageInfo)

                val scaleX = pdfWidth.toFloat() / page.paperSize.widthPt
                val scaleY = pdfHeight.toFloat() / page.paperSize.heightPt
                pdfPage.canvas.save()
                pdfPage.canvas.scale(scaleX, scaleY)

                ScoreRenderer.drawPage(
                    canvas = pdfPage.canvas,
                    page = page,
                    selectedSymbolIds = emptySet(),
                    showGuides = false,
                    highlightLine4 = false
                )
                pdfPage.canvas.restore()

                document.finishPage(pdfPage)
            }

            context.contentResolver.openOutputStream(uri)?.use { out ->
                document.writeTo(out)
            }
            true
        } catch (e: Exception) {
            e.printStackTrace()
            false
        } finally {
            document.close()
        }
    }

    const val HIGH_RES_EXPORT_SCALE = 3.0f
    const val DEFAULT_JPG_QUALITY = 85

    /**
     * Unified, consolidated renderer that generates a crisp, high-resolution Bitmap for a ScorePage.
     * Guarantees identical visual output, scaling, fonts, and rotation across both Direct-to-URI and Share-Intent export paths.
     * In JPG export, replaces transparent background with pure solid white.
     */
    fun renderPageToBitmap(
        page: ScorePage,
        isPng: Boolean,
        scale: Float = HIGH_RES_EXPORT_SCALE
    ): Bitmap {
        val maxPixels = 16_000_000L
        val rawW = page.paperSize.widthPt * scale
        val rawH = page.paperSize.heightPt * scale
        val totalPixels = rawW.toLong() * rawH.toLong()
        val effectiveScale = if (totalPixels > maxPixels) {
            val factor = kotlin.math.sqrt(maxPixels.toDouble() / totalPixels.toDouble()).toFloat()
            (scale * factor).coerceAtLeast(1.0f)
        } else {
            scale
        }

        val width = (page.paperSize.widthPt * effectiveScale).toInt().coerceAtLeast(1)
        val height = (page.paperSize.heightPt * effectiveScale).toInt().coerceAtLeast(1)

        val (bitmap, actualScale) = try {
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888) to effectiveScale
        } catch (oom: OutOfMemoryError) {
            // Fallback to standard resolution (1.0f)
            val fallbackW = page.paperSize.widthPt.toInt().coerceAtLeast(1)
            val fallbackH = page.paperSize.heightPt.toInt().coerceAtLeast(1)
            Bitmap.createBitmap(fallbackW, fallbackH, Bitmap.Config.ARGB_8888) to 1.0f
        }
        val canvas = Canvas(bitmap)

        // For JPG, replace transparent backdrop with solid white
        if (!isPng) {
            canvas.drawColor(android.graphics.Color.WHITE)
        }

        canvas.save()
        canvas.scale(actualScale, actualScale)

        ScoreRenderer.drawPage(
            canvas = canvas,
            page = page,
            selectedSymbolIds = emptySet(),
            showGuides = false,
            highlightLine4 = false
        )

        canvas.restore()
        return bitmap
    }

    /**
     * Exports a single page as a high-resolution PNG or JPG image file in cache for sharing.
     */
    fun exportPageToImage(
        context: Context,
        page: ScorePage,
        isPng: Boolean = true,
        quality: Int = if (isPng) 100 else DEFAULT_JPG_QUALITY,
        scale: Float = HIGH_RES_EXPORT_SCALE
    ): File {
        cleanupOldExports(context)
        val exportDir = File(context.cacheDir, "exports").apply { mkdirs() }
        val ext = if (isPng) "png" else "jpg"
        val fileName = "page_${page.pageNumber}_${System.currentTimeMillis()}.$ext"
        val imageFile = File(exportDir, fileName)

        val bitmap = renderPageToBitmap(page, isPng, scale)
        val compressFormat = if (isPng) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
        FileOutputStream(imageFile).use { out ->
            bitmap.compress(compressFormat, quality, out)
        }
        bitmap.recycle()

        return imageFile
    }

    /**
     * Writes image directly to a user-selected destination URI (Storage Access Framework).
     */
    fun writeImageToUri(
        context: Context,
        uri: Uri,
        page: ScorePage,
        isPng: Boolean = true,
        quality: Int = if (isPng) 100 else DEFAULT_JPG_QUALITY,
        scale: Float = HIGH_RES_EXPORT_SCALE
    ): Boolean {
        return try {
            val bitmap = renderPageToBitmap(page, isPng, scale)
            val compressFormat = if (isPng) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
            context.contentResolver.openOutputStream(uri)?.use { out ->
                bitmap.compress(compressFormat, quality, out)
            }
            bitmap.recycle()
            true
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }


    /**
     * Helper to share any generated file via Android's native share sheet.
     */
    fun shareFile(context: Context, file: File, mimeType: String, chooserTitle: String) {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file
        )

        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, chooserTitle))
    }
}
