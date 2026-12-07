package com.librecrate.app.sync.mega

import com.librecrate.app.keeper.tr
import com.librecrate.app.keeper.trf

import org.json.JSONObject
import java.math.BigInteger
import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Криптография протокола MEGA. Сверено с go-mega (utils.go, mega.go, hashcash.go)
 * и megajs (lib/crypto/aes.mjs, lib/crypto/index.mjs, lib/storage.mjs), обе под MIT.
 *
 * Только JDK/Android: javax.crypto, java.security, java.math.
 */
internal object MegaCrypto {

    val random = SecureRandom()

    private val ZERO_IV = ByteArray(16)

    // ---------------------------------------------------------------- base64url

    /** base64url без '=' (как base64.RawURLEncoding в go-mega и e64 в megajs). */
    fun b64e(b: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(b)

    /** Декодер MEGA принимает и url-, и обычный алфавит; '=' и пробелы игнорируются. */
    fun b64d(s: String): ByteArray {
        val sb = StringBuilder(s.length)
        for (c in s) {
            when (c) {
                '+' -> sb.append('-')
                '/' -> sb.append('_')
                '=', ' ', '\n', '\r', '\t' -> {}
                else -> sb.append(c)
            }
        }
        return try {
            Base64.getUrlDecoder().decode(sb.toString())
        } catch (e: IllegalArgumentException) {
            throw MegaException(MegaException.BAD_RESPONSE, tr("Некорректная строка base64 в ответе MEGA"), e)
        }
    }

    // ---------------------------------------------------------------- AES

    private fun cipher(transform: String, mode: Int, key: ByteArray, iv: ByteArray? = null): Cipher {
        val c = Cipher.getInstance(transform)
        val spec = SecretKeySpec(key, "AES")
        if (iv == null) c.init(mode, spec) else c.init(mode, spec, IvParameterSpec(iv))
        return c
    }

    fun ecbEncrypt(key: ByteArray, data: ByteArray): ByteArray =
        cipher("AES/ECB/NoPadding", Cipher.ENCRYPT_MODE, key).doFinal(data)

    fun ecbDecrypt(key: ByteArray, data: ByteArray): ByteArray =
        cipher("AES/ECB/NoPadding", Cipher.DECRYPT_MODE, key).doFinal(data)

    fun cbcEncrypt(key: ByteArray, data: ByteArray, iv: ByteArray = ZERO_IV): ByteArray =
        cipher("AES/CBC/NoPadding", Cipher.ENCRYPT_MODE, key, iv).doFinal(data)

    fun cbcDecrypt(key: ByteArray, data: ByteArray, iv: ByteArray = ZERO_IV): ByteArray =
        cipher("AES/CBC/NoPadding", Cipher.DECRYPT_MODE, key, iv).doFinal(data)

    /** AES-CTR MEGA: IV = nonce(8 байт) || счётчик блоков (8 байт, big-endian) с нуля. */
    fun ctr(key: ByteArray, nonce: ByteArray, data: ByteArray): ByteArray {
        val iv = ByteArray(16)
        System.arraycopy(nonce, 0, iv, 0, 8)
        return cipher("AES/CTR/NoPadding", Cipher.ENCRYPT_MODE, key, iv).doFinal(data)
    }

    /** AES-CTR MEGA с позиции pos (кратна 16): счётчик = pos / 16. Для потоковой обработки по частям. */
    fun ctrAt(key: ByteArray, nonce: ByteArray, pos: Long, data: ByteArray): ByteArray {
        require(pos % 16 == 0L) { "CTR position must be block-aligned" }
        val iv = ByteArray(16)
        System.arraycopy(nonce, 0, iv, 0, 8)
        val ctr = pos / 16
        for (i in 0 until 8) iv[15 - i] = (ctr ushr (8 * i)).toByte()
        return cipher("AES/CTR/NoPadding", Cipher.ENCRYPT_MODE, key, iv).doFinal(data)
    }

    /**
     * Мета-MAC файла по частям (тот же результат, что [fileMac]): чанки подаются по порядку,
     * границы — [chunkSizes]. Пустой файл — ни одного чанка.
     */
    class MacStream(key: ByteArray, nonce: ByteArray) {
        private val ecb = cipher("AES/ECB/NoPadding", Cipher.ENCRYPT_MODE, key)
        private val cbc = Cipher.getInstance("AES/CBC/NoPadding")
        private val keySpec = SecretKeySpec(key, "AES")
        private val iv = ByteArray(16).also { System.arraycopy(nonce, 0, it, 0, 8); System.arraycopy(nonce, 0, it, 8, 8) }
        private var acc = ByteArray(16)
        private var chunks = 0

        fun addChunk(buf: ByteArray, off: Int, len: Int) {
            cbc.init(Cipher.ENCRYPT_MODE, keySpec, IvParameterSpec(iv))
            val padded = padTo(buf.copyOfRange(off, off + len), 16)
            val out = cbc.doFinal(padded)
            acc = ecb.doFinal(xor(acc, out.copyOfRange(out.size - 16, out.size)))
            chunks++
        }

        fun finish(): ByteArray {
            if (chunks == 0) acc = ecb.doFinal(acc)
            return condense(acc)
        }
    }

    /** paddnull из go-mega: дополнить нулями до кратного q. */
    fun padTo(b: ByteArray, q: Int): ByteArray {
        val rem = b.size % q
        return if (rem == 0) b else b.copyOf(b.size + q - rem)
    }

    fun xor(a: ByteArray, b: ByteArray): ByteArray = ByteArray(a.size) { (a[it].toInt() xor b[it].toInt()).toByte() }

    // ---------------------------------------------------------------- вход

    /** prepare_key (аккаунты v1): 65536 раундов AES-ECB, ключи — 16-байтные куски пароля. */
    fun prepareKey(password: ByteArray): ByteArray {
        val p = padTo(password, 4)
        val ciphers = ArrayList<Cipher>()
        var j = 0
        while (j < p.size) {
            val k = ByteArray(16)
            System.arraycopy(p, j, k, 0, minOf(16, p.size - j))
            ciphers += cipher("AES/ECB/NoPadding", Cipher.ENCRYPT_MODE, k)
            j += 16
        }
        var pkey = byteArrayOf(
            0x93.toByte(), 0xC4.toByte(), 0x67, 0xE3.toByte(), 0x7D, 0xB0.toByte(), 0xC7.toByte(), 0xA4.toByte(),
            0xD1.toByte(), 0xBE.toByte(), 0x3F, 0x81.toByte(), 0x01, 0x52, 0xCB.toByte(), 0x56,
        )
        repeat(65536) { for (c in ciphers) pkey = c.doFinal(pkey) }
        return pkey
    }

    /** stringhash (v1, поле uh): XOR 32-битных слов email, затем 16384 раунда AES; байты 0..4 и 8..12. */
    fun stringhash(s: ByteArray, key: ByteArray): ByteArray {
        val p = padTo(s, 4)
        val h = ByteArray(16)
        var i = 0
        while (i < p.size) {
            val slot = ((i / 4) and 3) * 4
            for (b in 0 until 4) h[slot + b] = (h[slot + b].toInt() xor p[i + b].toInt()).toByte()
            i += 4
        }
        val c = cipher("AES/ECB/NoPadding", Cipher.ENCRYPT_MODE, key)
        var hb = h
        repeat(16384) { hb = c.doFinal(hb) }
        return hb.copyOfRange(0, 4) + hb.copyOfRange(8, 12)
    }

    /** PBKDF2-HMAC-SHA512 по байтам пароля (UTF-8), без зависимости от кодировки SecretKeyFactory. */
    fun pbkdf2Sha512(password: ByteArray, salt: ByteArray, iterations: Int, length: Int): ByteArray {
        val mac = Mac.getInstance("HmacSHA512")
        // HMAC с пустым ключом = HMAC с ключом {0}; SecretKeySpec пустой ключ не принимает.
        mac.init(SecretKeySpec(if (password.isEmpty()) byteArrayOf(0) else password, "HmacSHA512"))
        val out = ByteArray(length)
        var block = 1
        var off = 0
        while (off < length) {
            mac.update(salt)
            mac.update(byteArrayOf((block ushr 24).toByte(), (block ushr 16).toByte(), (block ushr 8).toByte(), block.toByte()))
            var u = mac.doFinal()
            val t = u.copyOf()
            for (r in 1 until iterations) {
                u = mac.doFinal(u)
                for (x in t.indices) t[x] = (t[x].toInt() xor u[x].toInt()).toByte()
            }
            val n = minOf(t.size, length - off)
            System.arraycopy(t, 0, out, off, n)
            off += n
            block++
        }
        return out
    }

    // ---------------------------------------------------------------- RSA (csid → sid)

    /** MPI: 2 байта длины в битах, затем байты числа. Возвращает число и смещение следующего. */
    fun readMpi(b: ByteArray, off: Int): Pair<BigInteger, Int> {
        if (off + 2 > b.size) throw MegaException(MegaException.KEY_FAILED, tr("Повреждённый ключ RSA"))
        val bits = ((b[off].toInt() and 0xff) shl 8) or (b[off + 1].toInt() and 0xff)
        val len = (bits + 7) ushr 3
        if (off + 2 + len > b.size) throw MegaException(MegaException.KEY_FAILED, tr("Повреждённый ключ RSA"))
        return BigInteger(1, b.copyOfRange(off + 2, off + 2 + len)) to off + 2 + len
    }

    /** privk (уже расшифрован мастер-ключом) = MPI p, q, d, u; sid = первые 43 байта m^d mod pq. */
    fun decryptSid(privk: ByteArray, csid: ByteArray): String {
        val (p, o1) = readMpi(privk, 0)
        val (q, o2) = readMpi(privk, o1)
        val (d, _) = readMpi(privk, o2)
        val (m, _) = readMpi(csid, 0)
        val n = p.multiply(q)
        if (n.signum() == 0) throw MegaException(MegaException.KEY_FAILED, tr("Повреждённый ключ RSA"))
        var r = m.modPow(d, n).toByteArray()
        if (r.size > 1 && r[0] == 0.toByte()) r = r.copyOfRange(1, r.size) // знаковый байт BigInteger
        if (r.size < 43) throw MegaException(MegaException.KEY_FAILED, tr("Не удалось расшифровать сессию MEGA"))
        return b64e(r.copyOf(43))
    }

    // ---------------------------------------------------------------- атрибуты узлов

    /** "MEGA" + JSON, нули до кратного 16, AES-CBC с нулевым IV. */
    fun encryptAttr(key: ByteArray, attrs: JSONObject): String {
        val plain = padTo(("MEGA" + attrs.toString()).toByteArray(UTF_8), 16)
        return b64e(cbcEncrypt(key, plain))
    }

    private val ATTR_JSON = Regex("""\{".*"\}""")

    /** null, если ключ не подошёл (нет префикса MEGA{" или JSON не разобрался). */
    fun decryptAttr(key: ByteArray, at: String): JSONObject? {
        if (at.isEmpty()) return null
        val data = try { b64d(at) } catch (e: MegaException) { return null }
        if (data.isEmpty() || data.size % 16 != 0) return null
        val plain = cbcDecrypt(key, data)
        var end = plain.indexOf(0.toByte())
        if (end < 0) end = plain.size
        val s = String(plain, 0, end, UTF_8)
        if (!s.startsWith("MEGA{\"")) return null
        return try {
            JSONObject(s.substring(4))
        } catch (e: Exception) {
            ATTR_JSON.find(s)?.let { runCatching { JSONObject(it.value) }.getOrNull() }
        }
    }

    // ---------------------------------------------------------------- файлы

    /** Границы чанков MEGA: 128K, 256K, … 1M, далее по 1M (getChunkSizes в go-mega). */
    fun chunkSizes(size: Long): List<Pair<Long, Int>> {
        val out = ArrayList<Pair<Long, Int>>()
        var p = 0L
        var left = size
        var i = 1
        while (left > 0) {
            var chunk = if (i <= 8) i * 131072 else 1048576
            if (left < chunk) chunk = left.toInt()
            out += p to chunk
            p += chunk
            left -= chunk
            i++
        }
        return out
    }

    /**
     * Метa-MAC файла (8 байт): chunk-MAC = последний блок AES-CBC(IV = nonce||nonce) по чанку
     * (с добивкой нулями), затем свёртка acc = AES(acc xor chunkMac), результат [a0^a1, a2^a3].
     * Пустой файл — как в go-mega: один пустой чанк с нулевым chunk-MAC.
     */
    fun fileMac(key: ByteArray, nonce: ByteArray, plain: ByteArray): ByteArray {
        val ecb = cipher("AES/ECB/NoPadding", Cipher.ENCRYPT_MODE, key)
        val iv = ByteArray(16)
        System.arraycopy(nonce, 0, iv, 0, 8)
        System.arraycopy(nonce, 0, iv, 8, 8)
        var acc = ByteArray(16)
        val chunks = chunkSizes(plain.size.toLong())
        if (chunks.isEmpty()) {
            acc = ecb.doFinal(acc) // xor с нулевым chunk-MAC ничего не меняет
        } else {
            val cbc = Cipher.getInstance("AES/CBC/NoPadding")
            for ((pos, sz) in chunks) {
                cbc.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
                val start = pos.toInt()
                val padded = padTo(plain.copyOfRange(start, start + sz), 16)
                val out = cbc.doFinal(padded)
                val chunkMac = out.copyOfRange(out.size - 16, out.size)
                acc = ecb.doFinal(xor(acc, chunkMac))
            }
        }
        return condense(acc)
    }

    private fun condense(m: ByteArray): ByteArray =
        ByteArray(8) { i -> if (i < 4) (m[i].toInt() xor m[i + 4].toInt()).toByte() else (m[i + 4].toInt() xor m[i + 8].toInt()).toByte() }

    /** 32-байтный ключ узла-файла: [key0..8 ^ nonce, key8..16 ^ mac, nonce, mac]. */
    fun packFileKey(key: ByteArray, nonce: ByteArray, mac: ByteArray): ByteArray {
        val out = ByteArray(32)
        for (i in 0 until 8) {
            out[i] = (key[i].toInt() xor nonce[i].toInt()).toByte()
            out[8 + i] = (key[8 + i].toInt() xor mac[i].toInt()).toByte()
        }
        System.arraycopy(nonce, 0, out, 16, 8)
        System.arraycopy(mac, 0, out, 24, 8)
        return out
    }

    /** AES-ключ файла (он же ключ атрибутов) из 32-байтного ключа узла. */
    fun fileAesKey(nodeKey: ByteArray): ByteArray = xor(nodeKey.copyOfRange(0, 16), nodeKey.copyOfRange(16, 32))

    class Encrypted(val data: ByteArray, val nodeKey: ByteArray)

    fun encryptFile(key: ByteArray, nonce: ByteArray, plain: ByteArray): Encrypted {
        val mac = fileMac(key, nonce, plain)
        return Encrypted(ctr(key, nonce, plain), packFileKey(key, nonce, mac))
    }

    /** Расшифровать и проверить MAC; при несовпадении — MegaException(MAC_MISMATCH). */
    fun decryptFile(nodeKey: ByteArray, cipherText: ByteArray, verify: Boolean = true): ByteArray {
        require(nodeKey.size == 32) { "file key must be 32 bytes" }
        val key = fileAesKey(nodeKey)
        val nonce = nodeKey.copyOfRange(16, 24)
        val plain = ctr(key, nonce, cipherText)
        if (verify) {
            val mac = fileMac(key, nonce, plain)
            if (!MessageDigest.isEqual(mac, nodeKey.copyOfRange(24, 32))) {
                throw MegaException(MegaException.MAC_MISMATCH, tr("Файл из MEGA повреждён: контрольная сумма (MAC) не сошлась"))
            }
        }
        return plain
    }

    // ---------------------------------------------------------------- hashcash (HTTP 402)

    /**
     * Решение hashcash-вызова "1:easiness:время:token" (заголовок X-Hashcash).
     * Буфер: 4 байта префикса + 262144 копии токена по 48 байт; ищем префикс, при котором
     * первые 4 байта SHA-256 (big-endian) <= порога. Ответ "1:token:base64(prefix)".
     * Перебор как в megajs (с нулевого префикса, инкремент little-endian).
     */
    fun solveHashcash(challenge: String, timeoutMs: Long = 5 * 60_000L): String {
        val parts = challenge.trim().split(':')
        if (parts.size != 4 || parts[0] != "1") throw MegaException(MegaException.HASHCASH, tr("Непонятный hashcash-вызов MEGA"))
        val e = parts[1].toIntOrNull()
        if (e == null || e !in 0..255) throw MegaException(MegaException.HASHCASH, tr("Непонятный hashcash-вызов MEGA"))
        val token = parts[3]
        val tok = b64d(token)
        if (tok.isEmpty() || tok.size > 48) throw MegaException(MegaException.HASHCASH, tr("Непонятный hashcash-вызов MEGA"))
        val threshold = ((((e and 63) shl 1) + 1).toLong() shl ((e shr 6) * 7 + 3)) and 0xFFFFFFFFL
        val slots = 262144
        val buf = ByteArray(4 + slots * 48)
        for (i in 0 until slots) System.arraycopy(tok, 0, buf, 4 + i * 48, tok.size)
        val md = MessageDigest.getInstance("SHA-256")
        val deadline = System.currentTimeMillis() + timeoutMs
        var n = 0
        while (true) {
            val h = md.digest(buf)
            val v = (((h[0].toLong() and 0xff) shl 24) or ((h[1].toLong() and 0xff) shl 16) or
                ((h[2].toLong() and 0xff) shl 8) or (h[3].toLong() and 0xff))
            if (v <= threshold) return "1:$token:${b64e(buf.copyOf(4))}"
            var j = 0
            while (true) {
                buf[j]++
                if (buf[j] != 0.toByte()) break
                j++
                if (j == 4) throw MegaException(MegaException.HASHCASH, tr("hashcash MEGA не решён"))
            }
            if (++n % 64 == 0 && System.currentTimeMillis() > deadline) {
                throw MegaException(MegaException.HASHCASH, tr("hashcash MEGA не решён за отведённое время"))
            }
        }
    }

    // ---------------------------------------------------------------- прочее

    private const val ALNUM = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"

    /** Поле "i" команд p/d (randString(10) в go-mega). */
    fun requestTag(): String = String(CharArray(10) { ALNUM[random.nextInt(ALNUM.length)] })

    fun randomBytes(n: Int): ByteArray = ByteArray(n).also { random.nextBytes(it) }
}
