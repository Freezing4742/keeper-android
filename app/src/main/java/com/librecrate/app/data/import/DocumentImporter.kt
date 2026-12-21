package com.librecrate.app.data.import
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import com.librecrate.app.data.import.ComicProcessor
import com.librecrate.app.util.ErrorLogger
import com.librecrate.app.data.import.ImageProcessor
import com.librecrate.app.data.import.PkPassProcessor
import com.librecrate.app.data.model.Document
import com.librecrate.app.data.vault.VaultRepository
import com.librecrate.app.reader.epub.EpubDocumentProcessor
import com.librecrate.app.reader.pdf.PdfDocumentProcessor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID


class DocumentImporter(
    private val context: Context,
    private val vaultRepository: VaultRepository,
) {
    companion object {
        private const val TAG = "DocumentImporter"
        private const val THUMB_SIDE = 480
    }
    sealed class ImportResult {
        data class Success(val document: Document) : ImportResult()
        data class Duplicate(val document: Document) : ImportResult()
    }
    private data class DocumentContent(
        val textContent: String?,
        val thumbnailData: ByteArray?,
    )
    suspend fun importDocument(uri: Uri, mimeType: String): ImportResult? = withContext(Dispatchers.IO) {
        val tmpDir = com.librecrate.app.keeper.Media.tmpDir(context)
        // keeper: страница уже лежит во временной папке «Хранителя» — не делаем ещё одну открытую копию
        val own = uri.scheme == "file" && uri.path?.let { File(it).canonicalFile.parentFile == tmpDir.canonicalFile } == true
        val tempFile = try {
            if (own) File(uri.path!!) else copyUriToTempFile(uri)
        } catch (e: Exception) {
            ErrorLogger.logException(context, TAG, "Failed to copy temp file", e); return@withContext null
        }
        try {
            val fileName = getFileName(uri) ?: "unknown"
            val content = processDocument(tempFile, mimeType)
            val docId = UUID.randomUUID().toString()
            // keeper: файл читает ядро по пути — в куче приложения он целиком не лежит (большой PDF не роняет приложение)
            val resultId = vaultRepository.importDocumentFromFile(
                id = docId, title = fileName, path = tempFile.absolutePath,
                mimeType = mimeType, author = "",
                description = "", textContent = content.textContent,
            )
            if (resultId == null) { ErrorLogger.logWarning(context, TAG, "importDocument returned null"); return@withContext null }
            val actualId = resultId
            val isDuplicate = actualId != docId
            if (!isDuplicate) {
                content.thumbnailData?.let { thumbData ->
                    vaultRepository.storeThumbnail(actualId, thumbData)
                }
            }
            val doc = vaultRepository.getDocument(actualId)
            if (doc == null) { ErrorLogger.logWarning(context, TAG, "importDocument: getDocument returned null for $actualId"); return@withContext null }
            if (isDuplicate) ImportResult.Duplicate(doc) else ImportResult.Success(doc)
        } catch (e: Throwable) { // и OutOfMemoryError: страница не сохранится, но приложение не падает
            ErrorLogger.logException(context, TAG, "Failed to import document", e); null

        } finally {
            if (!own) com.librecrate.app.keeper.Media.wipeFile(tempFile) // своё затирает вызывающий
        }
    }
    suspend fun importNote(title: String, content: String): ImportResult? = withContext(Dispatchers.IO) {
        val safeName = title.replace(Regex("[^a-zA-Z0-9_\\-]"), "_")
        val fileName = "$safeName.md"
        val docId = UUID.randomUUID().toString()
        val resultId = vaultRepository.importDocument(
            id = docId, title = title, fileData = content.encodeToByteArray(),
            mimeType = "text/markdown", author = "",
            description = content.take(200), textContent = content,
        )
        if (resultId == null) { ErrorLogger.logWarning(context, TAG, "importNote returned null"); return@withContext null }
        val actualId = resultId
        val isDuplicate = actualId != docId
        val doc = vaultRepository.getDocument(actualId)
        if (doc == null) { ErrorLogger.logWarning(context, TAG, "importNote: getDocument returned null for $actualId"); return@withContext null }
        if (isDuplicate) ImportResult.Duplicate(doc) else ImportResult.Success(doc)
    }
    private fun copyUriToTempFile(uri: Uri): File {
        val tempFile = File(com.librecrate.app.keeper.Media.tmpDir(context), "import_${UUID.randomUUID()}")
        context.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(tempFile).use { output -> input.copyTo(output) }
        } ?: throw IOException("Cannot open input stream for $uri")
        return tempFile
    }
    private fun getFileName(uri: Uri): String? {
        var name: String? = null
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (nameIndex >= 0) name = cursor.getString(nameIndex)
            }
        }
        return name
    }
    private suspend fun processDocument(file: File, mimeType: String): DocumentContent {
        return try {
            when {
                // keeper: миниатюра PDF — системным PdfRenderer (не mupdf в ядре), текст не извлекаем (поиск — по полям)
                mimeType == "application/pdf" -> {
                    val page = com.librecrate.app.keeper.Media.renderPdfFile(file, THUMB_SIDE, 1).firstOrNull()
                    DocumentContent(null, page?.let { thumbJpeg(it) })
                }
                mimeType == "application/epub+zip" -> {
                    val result = EpubDocumentProcessor().process(file, mimeType)
                    DocumentContent(result.textContent, result.thumbnailData)
                }
                // keeper: миниатюра фото — средствами Android (ядро картинки при сохранении не декодирует)
                mimeType.startsWith("image/") -> {
                    DocumentContent(null, com.librecrate.app.keeper.Media.decodeFile(file, THUMB_SIDE * 2)?.let { thumbJpeg(it) })
                }
                mimeType == "application/vnd.comicbook+zip" -> {
                    val result = ComicProcessor().process(file, mimeType)
                    DocumentContent(null, result.thumbnailBitmap?.toPngBytes())
                }
                mimeType == "application/vnd.apple.pkpass" -> {
                    val result = PkPassProcessor().process(file, mimeType)
                    DocumentContent(null, result.thumbnailBitmap?.toPngBytes())
                }
                else -> DocumentContent(null, null)
            }
        } catch (e: Throwable) {
            ErrorLogger.logWarning(context, TAG, "Failed to process document", e)
            DocumentContent(null, null)
        }
    }
    /** keeper: миниатюра для списков — до THUMB_SIDE по длинной стороне, JPEG. */
    private fun thumbJpeg(b: Bitmap): ByteArray {
        val k = THUMB_SIDE.toFloat() / maxOf(b.width, b.height)
        val t = if (k < 1f) Bitmap.createScaledBitmap(b, (b.width * k).toInt().coerceAtLeast(1), (b.height * k).toInt().coerceAtLeast(1), true) else b
        val out = ByteArrayOutputStream()
        t.compress(Bitmap.CompressFormat.JPEG, 88, out)
        return out.toByteArray()
    }
    private fun Bitmap.toPngBytes(): ByteArray {
        val out = ByteArrayOutputStream()
        compress(Bitmap.CompressFormat.PNG, 90, out)
        return out.toByteArray()
    }
}
