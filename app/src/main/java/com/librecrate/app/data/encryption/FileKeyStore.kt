package com.librecrate.app.data.encryption

import com.librecrate.app.keeper.tr
import com.librecrate.app.keeper.trf

import java.io.File

class FileKeyStore(private val dir: File) : KeyStore {
    override fun read(name: String): ByteArray? {
        val file = File(dir, name)
        return if (file.exists()) file.readBytes() else null
    }

    override fun write(name: String, data: ByteArray) {
        dir.mkdirs()
        // атомарно: обрыв записи не оставит обрезанный ключ (иначе хранилище не открыть)
        val tmp = File(dir, "$name.tmp")
        java.io.FileOutputStream(tmp).use { it.write(data); it.fd.sync() }
        if (!tmp.renameTo(File(dir, name))) { tmp.delete(); throw java.io.IOException(trf("не удалось записать {0}", name)) }
    }

    override fun delete(name: String) {
        File(dir, name).delete()
    }

    override fun exists(name: String): Boolean = File(dir, name).exists()
}
