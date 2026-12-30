package com.librecrate.app.keeper

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color as AColor
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/**
 * Работа с фото и PDF. Расшифрованные данные живут только в памяти; временные файлы (снимок камеры до шифрования,
 * PDF для PdfRenderer) — в закрытой папке приложения keeper-tmp, удаляются сразу после использования и при каждой блокировке.
 */
object Media {
    private const val MAX_SIDE = 4000

    fun tmpDir(ctx: Context): File = File(ctx.cacheDir, "keeper-tmp").apply { mkdirs() }

    /** Стереть все временные файлы (при запуске и при блокировке). */
    fun wipeTemp(ctx: Context) { tmpDir(ctx).listFiles()?.forEach { wipeFile(it) } }

    /** «Поделиться»: расшифрованная копия страницы для другого приложения (своя папка, отдаётся через FileProvider).
     *  Живёт, пока её читает получатель; стирается при следующем запуске и перед следующим «Поделиться». */
    fun shareDir(ctx: Context): File = File(ctx.cacheDir, "keeper-share").apply { mkdirs() }
    fun wipeShare(ctx: Context) { shareDir(ctx).listFiles()?.forEach { wipeFile(it) } }
    /** При блокировке: стереть копии старше 2 минут (получатель за это время файл уже прочитал). */
    fun wipeShareOld(ctx: Context, maxAgeMs: Long = 120_000) {
        val now = System.currentTimeMillis()
        shareDir(ctx).listFiles()?.filter { now - it.lastModified() > maxAgeMs }?.forEach { wipeFile(it) }
    }

    /** При запуске: остатки прежних путей импорта/копий в общем кэше (могли остаться после падения процесса). */
    fun wipeStale(ctx: Context) {
        wipeShare(ctx)
        ctx.cacheDir.listFiles()?.filter { it.isFile && (it.name.startsWith("import_") || it.name.startsWith("backup_")) }?.forEach { wipeFile(it) }
    }

    /** Затереть файл нулями целиком и удалить. */
    fun wipeFile(f: File) {
        runCatching {
            if (f.isFile) java.io.RandomAccessFile(f, "rws").use { raf ->
                val zero = ByteArray(64 * 1024); var left = raf.length()
                while (left > 0) { val n = minOf(left, zero.size.toLong()).toInt(); raf.write(zero, 0, n); left -= n }
            }
        }
        f.delete()
    }

    /** Скопировать выбранный файл во временную папку (для PDF). */
    suspend fun copyToTemp(ctx: Context, uri: Uri, ext: String): File? = withContext(Dispatchers.IO) {
        val f = File(tmpDir(ctx), "in-${UUID.randomUUID()}$ext")
        runCatching { ctx.contentResolver.openInputStream(uri)!!.use { i -> f.outputStream().use { i.copyTo(it) } }; f }
            .getOrElse { wipeFile(f); null }
    }

    /** Прочитать картинку с учётом поворота из EXIF, уменьшить до MAX_SIDE. Ошибка чтения (нет доступа, файл исчез) — null. */
    suspend fun loadOriented(ctx: Context, uri: Uri): Bitmap? = withContext(Dispatchers.IO) { runCatching { loadOrientedUnsafe(ctx, uri) }.getOrNull() }

    /** Картинка из байтов в памяти (снимок своей камеры) с учётом поворота. */
    suspend fun decodeOriented(bytes: ByteArray, deg: Int): Bitmap? = withContext(Dispatchers.IO) {
        runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / sample > MAX_SIDE) sample *= 2
            val b = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return@runCatching null
            if (deg == 0) b else rotate(b, deg)
        }.getOrNull()
    }

    private fun loadOrientedUnsafe(ctx: Context, uri: Uri): Bitmap? {
        // Android 9+: ImageDecoder надёжно читает HEIC/WebP/современные форматы галереи и сам применяет поворот.
        if (android.os.Build.VERSION.SDK_INT >= 28) runCatching {
            val src = android.graphics.ImageDecoder.createSource(ctx.contentResolver, uri)
            return android.graphics.ImageDecoder.decodeBitmap(src) { dec, info, _ ->
                dec.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE // мягкий bitmap — можно рисовать на канве и обрезать
                dec.isMutableRequired = false
                val w = info.size.width; val h = info.size.height
                var s = 1
                while (maxOf(w, h) / s > MAX_SIDE) s *= 2
                if (s > 1) dec.setTargetSampleSize(s)
            }
        }
        // запасной путь (старые Android или сбой ImageDecoder) — BitmapFactory + EXIF вручную
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) } ?: return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > MAX_SIDE) sample *= 2
        val bmp = ctx.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: return null
        val deg = runCatching {
            ctx.contentResolver.openInputStream(uri)?.use { ExifInterface(it).rotationDegrees } ?: 0
        }.getOrDefault(0)
        return if (deg == 0) bmp else rotate(bmp, deg)
    }

    fun rotate(b: Bitmap, deg: Int): Bitmap =
        Bitmap.createBitmap(b, 0, 0, b.width, b.height, Matrix().apply { postRotate(deg.toFloat()) }, true)

    /** Обрезка по долям (0..1). */
    fun crop(b: Bitmap, l: Float, t: Float, r: Float, btm: Float): Bitmap {
        val x = (l * b.width).toInt().coerceIn(0, b.width - 1)
        val y = (t * b.height).toInt().coerceIn(0, b.height - 1)
        val w = ((r - l) * b.width).toInt().coerceIn(1, b.width - x)
        val h = ((btm - t) * b.height).toInt().coerceIn(1, b.height - y)
        return Bitmap.createBitmap(b, x, y, w, h)
    }

    /** Сохранить готовую страницу в JPEG без EXIF (без геометки и данных телефона) во временный файл для импорта. */
    suspend fun toTempJpeg(ctx: Context, b: Bitmap): File = withContext(Dispatchers.IO) {
        val f = File(tmpDir(ctx), "page-${UUID.randomUUID()}.jpg")
        f.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        f
    }

    /** Декодировать расшифрованную картинку для просмотра (до 4096 по длинной стороне — хватает читать номера). */
    fun decode(bytes: ByteArray, maxSide: Int = 4096): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        var s = 1
        while (maxOf(o.outWidth, o.outHeight) / s > maxSide) s *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = s })
    }

    /**
     * PDF для PdfRenderer без файла на диске: на Android 11+ — анонимный файл в памяти (memfd), иначе временный
     * файл в keeper-tmp (вернётся вторым значением — его затирает вызывающий).
     */
    fun pdfDescriptor(ctx: Context, bytes: ByteArray): Pair<ParcelFileDescriptor, File?> {
        if (android.os.Build.VERSION.SDK_INT >= 30) runCatching {
            val fd = android.system.Os.memfd_create("keeper-pdf", 0)
            try {
                java.io.FileOutputStream(fd).write(bytes)
                android.system.Os.lseek(fd, 0, android.system.OsConstants.SEEK_SET)
                return ParcelFileDescriptor.dup(fd) to null
            } finally { android.system.Os.close(fd) }
        }
        val f = File(tmpDir(ctx), "pdf-${UUID.randomUUID()}.pdf")
        f.writeBytes(bytes)
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY) to f
    }

    /** Отрисовать все страницы PDF в картинки. Временный файл стирается сразу после отрисовки. */
    /** Первая страница(ы) PDF прямо из файла — без чтения его целиком в память. */
    suspend fun renderPdfFile(file: File, targetWidth: Int, maxPages: Int = 1): List<Bitmap> = withContext(Dispatchers.IO) {
        runCatching {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                PdfRenderer(fd).use { r ->
                    (0 until minOf(r.pageCount, maxPages)).map { i ->
                        r.openPage(i).use { p ->
                            val h = (targetWidth.toFloat() * p.height / p.width).toInt().coerceAtLeast(1)
                            Bitmap.createBitmap(targetWidth, h, Bitmap.Config.ARGB_8888).also { bmp ->
                                bmp.eraseColor(AColor.WHITE)
                                p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            }
                        }
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    /** Картинка из файла, уменьшенная при чтении (sample) — без чтения файла целиком в память. */
    fun decodeFile(file: File, maxSide: Int): Bitmap? = runCatching {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, o)
        var s = 1
        while (maxOf(o.outWidth, o.outHeight) / s > maxSide) s *= 2
        BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = s })
    }.getOrNull()

    suspend fun renderPdf(ctx: Context, bytes: ByteArray, targetWidth: Int = 2000, maxPages: Int = 60): List<Bitmap> = withContext(Dispatchers.IO) {
        var f: File? = null
        try {
            val (pfd, file) = pdfDescriptor(ctx, bytes); f = file
            pfd.use { fd ->
                PdfRenderer(fd).use { r ->
                    (0 until minOf(r.pageCount, maxPages)).map { i ->
                        r.openPage(i).use { p ->
                            val w = targetWidth
                            val h = (w.toFloat() * p.height / p.width).toInt().coerceAtLeast(1)
                            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { bmp ->
                                bmp.eraseColor(AColor.WHITE)
                                p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            }
                        }
                    }
                }
            }
        } catch (e: Exception) {
            emptyList() // PDF с паролем или повреждённый — без превью
        } finally {
            f?.let { wipeFile(it) }
        }
    }
}
