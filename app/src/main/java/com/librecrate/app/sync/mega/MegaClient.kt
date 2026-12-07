package com.librecrate.app.sync.mega

import com.librecrate.app.keeper.tr
import com.librecrate.app.keeper.trf

import com.librecrate.app.sync.mega.MegaCrypto.b64d
import com.librecrate.app.sync.mega.MegaCrypto.b64e
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets.UTF_8
import java.security.SecureRandom
import java.util.Locale

/**
 * Минимальный клиент облака MEGA на прямых вызовах JSON-API (без MEGA SDK).
 * Протокол сверен с go-mega (github.com/t3rm1n4l/go-mega) и megajs (github.com/qgustavor/mega), MIT.
 *
 * Все функции блокирующие — вызывать из Dispatchers.IO. uploadFile/downloadToFile держат в памяти одну часть файла.
 *
 * @param http транспорт: POST при body != null, иначе GET; вернуть тело ответа, при HTTP-ошибке
 *   бросить IOException (лучше [MegaHttpException]). По умолчанию — HttpURLConnection с решением
 *   hashcash-вызова (HTTP 402 + X-Hashcash), как в go-mega/megajs.
 * @param sleep пауза между повторами (подменяется в тестах).
 */
class MegaClient(
    private val http: (url: String, body: ByteArray?) -> ByteArray = DEFAULT_HTTP,
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
    private val apiUrl: String = API_URL,
) {
    private val lock = Any()
    private var seqNo: Long = SecureRandom().nextInt(Int.MAX_VALUE).toLong()

    @Volatile private var sid: String? = null
    @Volatile private var masterKey: ByteArray? = null
    @Volatile private var email: String? = null

    val isLoggedIn: Boolean get() = sid != null && masterKey != null

    // ================================================================ вход/выход

    /**
     * Вход по паролю. us0 → версия аккаунта: v1 — prepare_key + stringhash(email),
     * v2 — PBKDF2-HMAC-SHA512(пароль, соль из us0, 100000) → [ключ пароля 16 | uh 16].
     * Затем us → k (мастер-ключ, зашифрован ключом пароля), privk (RSA, мастер-ключом), csid → sid.
     */
    fun login(email: String, password: String, twoFactorCode: String? = null): MegaSession {
        clearLocal()
        val em = email.trim().lowercase(Locale.ROOT) // MEGA приводит email к нижнему регистру
        val pre = apiObject(JSONObject().put("a", "us0").put("user", em), loginContext = true)
        val pw = password.toByteArray(UTF_8)
        val passKey: ByteArray
        val uh: String
        when (val v = pre.optInt("v", 0)) {
            1 -> {
                passKey = MegaCrypto.prepareKey(pw)
                uh = b64e(MegaCrypto.stringhash(em.toByteArray(UTF_8), passKey))
            }
            2 -> {
                val saltStr = pre.optString("s", "")
                if (saltStr.isEmpty()) throw MegaException(MegaException.BAD_RESPONSE, tr("MEGA не прислал соль для входа"))
                val dk = MegaCrypto.pbkdf2Sha512(pw, b64d(saltStr), 100000, 32)
                passKey = dk.copyOfRange(0, 16)
                uh = b64e(dk.copyOfRange(16, 32))
            }
            else -> throw MegaException(MegaException.UNSUPPORTED, trf("Версия аккаунта MEGA ({0}) не поддерживается", v))
        }
        val req = JSONObject().put("a", "us").put("user", em).put("uh", uh)
        val code = twoFactorCode?.trim()?.replace(" ", "")
        if (!code.isNullOrEmpty()) req.put("mfa", code)
        val res = apiObject(req, loginContext = true)

        val kStr = res.optString("k", "")
        val privkStr = res.optString("privk", "")
        val csidStr = res.optString("csid", "")
        if (kStr.isEmpty() || privkStr.isEmpty() || csidStr.isEmpty()) {
            throw MegaException(
                MegaException.UNSUPPORTED,
                tr("MEGA не выдал полноценную сессию (аккаунт не подтверждён или не завершена настройка)"),
            )
        }
        val encK = b64d(kStr)
        if (encK.size != 16) throw MegaException(MegaException.BAD_RESPONSE, tr("Неожиданный формат ключа MEGA"))
        val mk = MegaCrypto.ecbDecrypt(passKey, encK)
        val privkEnc = b64d(privkStr)
        if (privkEnc.isEmpty() || privkEnc.size % 16 != 0) {
            throw MegaException(MegaException.BAD_RESPONSE, tr("Неожиданный формат ключа RSA MEGA"))
        }
        val newSid = try {
            MegaCrypto.decryptSid(MegaCrypto.ecbDecrypt(mk, privkEnc), b64d(csidStr))
        } catch (e: MegaException) {
            throw e
        } catch (e: Exception) {
            throw MegaException(MegaException.KEY_FAILED, tr("Не удалось расшифровать сессию MEGA"), e)
        }
        this.masterKey = mk
        this.email = em
        this.sid = newSid
        return MegaSession(em, newSid, mk.copyOf()) // копия: logout() затирает свой экземпляр ключа
    }

    /** Восстановить сессию без пароля. Сеть не трогает; истёкшая сессия даст -15 на первом запросе. */
    fun resume(session: MegaSession) {
        masterKey = session.masterKey.copyOf()
        email = session.email
        sid = session.sid
    }

    /** Завершить сессию на сервере (sml) и забыть ключи локально в любом случае. */
    fun logout() {
        try {
            if (sid != null) api(JSONObject().put("a", "sml"))
        } catch (e: MegaException) {
            if (e.code != -15) throw e
        } finally {
            clearLocal()
        }
    }

    private fun clearLocal() {
        masterKey?.fill(0)
        masterKey = null
        sid = null
        email = null
    }

    // ================================================================ узлы

    /** Папка по пути от корня облака ("Хранитель", "A/B"); недостающие создаются. */
    fun ensureFolder(path: String): String {
        val segs = path.split('/').map { it.trim() }.filter { it.isNotEmpty() }
        val tree = fetchTree()
        var cur = tree.root
        for (seg in segs) {
            val existing = tree.nodes
                .filter { it.isFolder && it.parent == cur && it.name == seg }
                .minByOrNull { it.mtime }
            cur = existing?.handle ?: createFolder(cur, seg).handle
        }
        return cur
    }

    /** Содержимое папки (файлы и подпапки). Узлы, ключ которых не расшифровать, пропускаются. */
    fun list(folderHandle: String): List<MegaNode> =
        fetchTree().nodes.filter { it.parent == folderHandle }.sortedBy { it.name }

    /** Загрузить файл; одноимённые файлы в папке после успешной загрузки удаляются (замена). */
    fun upload(folderHandle: String, name: String, data: ByteArray, replace: List<MegaNode>? = null): MegaNode {
        val mk = requireKey()
        require(name.isNotEmpty()) { "empty file name" }
        val old = replace ?: list(folderHandle).filter { !it.isFolder && it.name == name }

        val key = MegaCrypto.randomBytes(16)
        val nonce = MegaCrypto.randomBytes(8)
        val enc = MegaCrypto.encryptFile(key, nonce, data)

        val u = apiObject(
            JSONObject().put("a", "u").put("ssl", 2).put("s", data.size.toLong())
                .put("ms", 0).put("r", 0).put("e", 0).put("v", 2),
        )
        val pUrl = u.optString("p", "")
        if (!pUrl.startsWith("http")) throw MegaException(MegaException.BAD_RESPONSE, tr("MEGA не дал адрес загрузки"))
        val url = httpsify(pUrl)

        val chunks = MegaCrypto.chunkSizes(data.size.toLong()).ifEmpty { listOf(0L to 0) }
        var token: ByteArray? = null
        for ((pos, sz) in chunks) {
            val start = pos.toInt()
            val resp = uploadChunk("$url/$pos", enc.data.copyOfRange(start, start + sz))
            if (resp.isNotEmpty()) token = resp
        }
        val handle = completionHandle(
            token ?: throw MegaException(MegaException.BAD_RESPONSE, tr("MEGA не вернул код завершения загрузки")),
        )

        val n = JSONObject()
            .put("h", handle)
            .put("t", 0)
            .put("a", MegaCrypto.encryptAttr(key, JSONObject().put("n", name)))
            .put("k", b64e(MegaCrypto.ecbEncrypt(mk, enc.nodeKey)))
        val res = apiObject(
            JSONObject().put("a", "p").put("t", folderHandle).put("n", JSONArray().put(n)).put("i", MegaCrypto.requestTag()),
        )
        val node = firstNode(res, mk)

        // Замена: старые одноимённые удаляем; сбой здесь не отменяет загрузку,
        // оставшиеся дубли уберёт следующая загрузка с тем же именем.
        for (o in old) {
            try { delete(o.handle) } catch (_: MegaException) {}
        }
        return node
    }

    /** Скачать и расшифровать файл, проверив MAC. */
    fun download(node: MegaNode): ByteArray {
        requireKey()
        if (node.isFolder) throw MegaException(-2, tr("Нельзя скачать папку"))
        val nodeKey = b64d(node.key)
        if (nodeKey.size != 32) throw MegaException(MegaException.KEY_FAILED, tr("У файла нет ключа расшифровки"))
        val g = apiObject(JSONObject().put("a", "g").put("g", 1).put("n", node.handle).put("ssl", 2))
        val e = g.optInt("e", 0)
        if (e < 0) throw MegaException.of(e)
        val size = g.optLong("s", -1)
        if (size == 0L) return ByteArray(0) // пустой файл: MAC не проверяется (как go-mega и megajs)
        if (size < 0 || size > Int.MAX_VALUE - 64) throw MegaException(MegaException.BAD_RESPONSE, tr("Недопустимый размер файла"))
        val gv = g.opt("g")
        if (gv !is String || !gv.startsWith("http")) {
            throw MegaException(MegaException.BAD_RESPONSE, tr("MEGA не дал адрес скачивания (возможно, превышен лимит)"))
        }
        val cipherText = transfer("${httpsify(gv)}/0-${size - 1}", null)
        if (cipherText.size.toLong() != size) {
            throw MegaException(MegaException.BAD_RESPONSE, trf("Скачан неполный файл: {0} из {1} байт", cipherText.size, size))
        }
        return MegaCrypto.decryptFile(nodeKey, cipherText)
    }

    /** Папка по пути (недостающие создаются), её содержимое и корзина — за одно чтение дерева. */
    class Folder(val handle: String, val children: List<MegaNode>, val rubbish: String?, val rubbishChildren: List<MegaNode>)

    fun openFolder(path: String): Folder {
        val segs = path.split('/').map { it.trim() }.filter { it.isNotEmpty() }
        val tree = fetchTree()
        var cur = tree.root
        val created = ArrayList<MegaNode>()
        for (seg in segs) {
            val existing = tree.nodes.filter { it.isFolder && it.parent == cur && it.name == seg }.minByOrNull { it.mtime }
            cur = existing?.handle ?: createFolder(cur, seg).also { created += it }.handle
        }
        val rb = tree.rubbish
        return Folder(cur, tree.nodes.filter { it.parent == cur }.sortedBy { it.name }, rb,
            if (rb == null) emptyList() else tree.nodes.filter { it.parent == rb })
    }

    /**
     * Загрузить файл с диска по частям (в памяти — один чанк, не весь файл). Прежние версии [replace]
     * переносятся в корзину MEGA; в корзине остаются [keepInRubbish] последних одноимённых копий.
     */
    fun uploadFile(folder: Folder, name: String, file: java.io.File, replace: List<MegaNode>, keepInRubbish: Int = 2): MegaNode {
        val mk = requireKey()
        require(name.isNotEmpty()) { "empty file name" }
        val size = file.length()
        if (size == 0L) return upload(folder.handle, name, ByteArray(0), replace)
        val key = MegaCrypto.randomBytes(16)
        val nonce = MegaCrypto.randomBytes(8)
        val u = apiObject(
            JSONObject().put("a", "u").put("ssl", 2).put("s", size).put("ms", 0).put("r", 0).put("e", 0).put("v", 2),
        )
        val pUrl = u.optString("p", "")
        if (!pUrl.startsWith("http")) throw MegaException(MegaException.BAD_RESPONSE, tr("MEGA не дал адрес загрузки"))
        val url = httpsify(pUrl)
        val mac = MegaCrypto.MacStream(key, nonce)
        var token: ByteArray? = null
        java.io.RandomAccessFile(file, "r").use { raf ->
            for ((pos, sz) in MegaCrypto.chunkSizes(size)) {
                val plain = ByteArray(sz)
                raf.seek(pos); raf.readFully(plain)
                mac.addChunk(plain, 0, sz)
                val resp = uploadChunk("$url/$pos", MegaCrypto.ctrAt(key, nonce, pos, plain))
                plain.fill(0)
                if (resp.isNotEmpty()) token = resp
            }
        }
        val handle = completionHandle(token ?: throw MegaException(MegaException.BAD_RESPONSE, tr("MEGA не вернул код завершения загрузки")))
        val nodeKey = MegaCrypto.packFileKey(key, nonce, mac.finish())
        val n = JSONObject()
            .put("h", handle).put("t", 0)
            .put("a", MegaCrypto.encryptAttr(key, JSONObject().put("n", name)))
            .put("k", b64e(MegaCrypto.ecbEncrypt(mk, nodeKey)))
        val res = apiObject(JSONObject().put("a", "p").put("t", folder.handle).put("n", JSONArray().put(n)).put("i", MegaCrypto.requestTag()))
        val node = firstNode(res, mk)
        // прежние версии — в корзину (сбой тут не отменяет загрузку; дубли уберёт следующая загрузка)
        val rb = folder.rubbish
        for (o in replace) {
            try { if (rb != null) trash(o.handle, rb) else delete(o.handle) } catch (_: MegaException) {}
        }
        if (rb != null) {
            val keepOld = (keepInRubbish - replace.size).coerceAtLeast(0)
            folder.rubbishChildren.filter { !it.isFolder && it.name == name }.sortedByDescending { it.mtime }.drop(keepOld)
                .forEach { try { delete(it.handle) } catch (_: MegaException) {} }
        }
        return node
    }

    /** Скачать файл в [out] по диапазонам, расшифровывая и сверяя MAC по ходу. При ошибке [out] удаляется. */
    fun downloadToFile(node: MegaNode, out: java.io.File) {
        requireKey()
        if (node.isFolder) throw MegaException(-2, tr("Нельзя скачать папку"))
        val nodeKey = b64d(node.key)
        if (nodeKey.size != 32) throw MegaException(MegaException.KEY_FAILED, tr("У файла нет ключа расшифровки"))
        val g = apiObject(JSONObject().put("a", "g").put("g", 1).put("n", node.handle).put("ssl", 2))
        val e = g.optInt("e", 0)
        if (e < 0) throw MegaException.of(e)
        val size = g.optLong("s", -1)
        if (size < 0) throw MegaException(MegaException.BAD_RESPONSE, tr("Недопустимый размер файла"))
        if (size == 0L) { out.writeBytes(ByteArray(0)); return }
        val gv = g.opt("g")
        if (gv !is String || !gv.startsWith("http")) throw MegaException(MegaException.BAD_RESPONSE, tr("MEGA не дал адрес скачивания (возможно, превышен лимит)"))
        val base = httpsify(gv)
        val key = MegaCrypto.fileAesKey(nodeKey)
        val nonce = nodeKey.copyOfRange(16, 24)
        val mac = MegaCrypto.MacStream(key, nonce)
        val chunks = MegaCrypto.chunkSizes(size)
        try {
            java.io.FileOutputStream(out).use { os ->
                var i = 0
                while (i < chunks.size) {
                    val start = chunks[i].first
                    var len = 0L; var j = i
                    while (j < chunks.size && (j == i || len + chunks[j].second <= RANGE_MAX)) { len += chunks[j].second; j++ }
                    val ct = transfer("$base/$start-${start + len - 1}", null)
                    if (ct.size.toLong() != len) throw MegaException(MegaException.BAD_RESPONSE, tr("Скачан неполный файл"))
                    val pt = MegaCrypto.ctrAt(key, nonce, start, ct)
                    var off = 0
                    for (k in i until j) { mac.addChunk(pt, off, chunks[k].second); off += chunks[k].second }
                    os.write(pt); pt.fill(0)
                    i = j
                }
                os.fd.sync()
            }
            if (!java.security.MessageDigest.isEqual(mac.finish(), nodeKey.copyOfRange(24, 32))) {
                throw MegaException(MegaException.MAC_MISMATCH, tr("Файл из MEGA повреждён: контрольная сумма (MAC) не сошлась"))
            }
        } catch (t: Throwable) { out.delete(); throw t }
    }

    /** Перенести узел в корзину MEGA (команда m): прежняя версия остаётся на случай отката. */
    fun trash(handle: String, rubbish: String) {
        requireKey()
        api(JSONObject().put("a", "m").put("n", handle).put("t", rubbish).put("i", MegaCrypto.requestTag()))
    }

    /** Удалить узел насовсем (команда d, минуя корзину). */
    fun delete(handle: String) {
        requireKey()
        api(JSONObject().put("a", "d").put("n", handle).put("i", MegaCrypto.requestTag()))
    }

    /** (занято, всего) байт. */
    fun quota(): Pair<Long, Long> {
        requireKey()
        val q = apiObject(JSONObject().put("a", "uq").put("strg", 1).put("xfer", 1))
        return q.optLong("cstrg", 0) to q.optLong("mstrg", 0)
    }

    // ================================================================ внутреннее

    private class Tree(val root: String, val nodes: List<MegaNode>, val rubbish: String? = null)

    private fun fetchTree(): Tree {
        val mk = requireKey()
        val res = apiObject(JSONObject().put("a", "f").put("c", 1))
        val arr = res.optJSONArray("f") ?: throw MegaException(MegaException.BAD_RESPONSE, tr("Нет списка файлов в ответе MEGA"))
        var root: String? = null
        var rubbish: String? = null
        val nodes = ArrayList<MegaNode>(arr.length())
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            if (item.optInt("t", -1) == TYPE_ROOT) root = item.optString("h")
            if (item.optInt("t", -1) == TYPE_RUBBISH) rubbish = item.optString("h")
            parseNode(item, mk)?.let { nodes += it }
        }
        return Tree(root ?: throw MegaException(MegaException.BAD_RESPONSE, tr("В ответе MEGA нет корня облака")), nodes, rubbish)
    }

    private fun createFolder(parent: String, name: String): MegaNode {
        val mk = requireKey()
        val key = MegaCrypto.randomBytes(16)
        val n = JSONObject()
            .put("h", "xxxxxxxx")
            .put("t", TYPE_FOLDER)
            .put("a", MegaCrypto.encryptAttr(key, JSONObject().put("n", name)))
            .put("k", b64e(MegaCrypto.ecbEncrypt(mk, key)))
        val res = apiObject(
            JSONObject().put("a", "p").put("t", parent).put("n", JSONArray().put(n)).put("i", MegaCrypto.requestTag()),
        )
        return firstNode(res, mk)
    }

    private fun firstNode(res: JSONObject, mk: ByteArray): MegaNode {
        val item = res.optJSONArray("f")?.optJSONObject(0)
            ?: throw MegaException(MegaException.BAD_RESPONSE, tr("MEGA не вернул созданный узел"))
        return parseNode(item, mk) ?: throw MegaException(MegaException.KEY_FAILED, tr("Не удалось расшифровать созданный узел"))
    }

    /**
     * Узел из ответа f/p. k = "владелец:ключ[/владелец2:ключ2]"; ключ — AES-ECB мастер-ключом
     * (файл 32 байта, папка 16). Перебираем варианты (сначала владельца узла), признак верного
     * ключа — расшифровка атрибутов в MEGA{"… (как в megajs). Ключи общих папок и RSA не поддержаны.
     */
    internal fun parseNode(item: JSONObject, mk: ByteArray): MegaNode? {
        val t = item.optInt("t", -1)
        if (t != TYPE_FILE && t != TYPE_FOLDER) return null
        val kStr = item.optString("k", "")
        if (kStr.isEmpty()) return null
        val owner = item.optString("u", "")
        val alts = kStr.split('/').mapNotNull { part ->
            val i = part.indexOf(':')
            if (i < 0) null else part.substring(0, i) to part.substring(i + 1)
        }.sortedBy { if (it.first == owner) 0 else 1 }
        val need = if (t == TYPE_FILE) 32 else 16
        for ((_, kb) in alts) {
            val enc = try { b64d(kb) } catch (_: MegaException) { continue }
            if (enc.size != need) continue
            val nodeKey = MegaCrypto.ecbDecrypt(mk, enc)
            val attrKey = if (t == TYPE_FILE) MegaCrypto.fileAesKey(nodeKey) else nodeKey
            val attrs = MegaCrypto.decryptAttr(attrKey, item.optString("a", "")) ?: continue
            return MegaNode(
                name = attrs.optString("n", ""),
                handle = item.optString("h", ""),
                size = item.optLong("s", 0),
                mtime = item.optLong("ts", 0),
                isFolder = t == TYPE_FOLDER,
                parent = item.optString("p", ""),
                key = b64e(nodeKey),
            )
        }
        return null
    }

    private fun requireKey(): ByteArray =
        masterKey?.takeIf { sid != null } ?: throw MegaException(MegaException.NOT_LOGGED_IN, tr("Вход в MEGA не выполнен"))

    private fun apiObject(cmd: JSONObject, loginContext: Boolean = false): JSONObject =
        api(cmd, loginContext) as? JSONObject
            ?: throw MegaException(MegaException.BAD_RESPONSE, trf("Неожиданный ответ MEGA на команду {0}", cmd.optString("a")))

    /**
     * Один запрос к /cs: тело [cmd], ответ — массив (берём элемент 0) или число-ошибка.
     * Номер id последовательный, при повторах (-3, сбой сети/HTTP) остаётся тем же, как в go-mega —
     * сервер по нему распознаёт повтор уже выполненной команды.
     */
    internal fun api(cmd: JSONObject, loginContext: Boolean = false): Any {
        val body = JSONArray().put(cmd).toString().toByteArray(UTF_8)
        val url = synchronized(lock) {
            val s = sid
            "$apiUrl/cs?id=${seqNo++}" + (if (s != null) "&sid=$s" else "")
        }
        var delay = RETRY_START_MS
        var last: Exception? = null
        for (attempt in 0..MAX_RETRIES) {
            if (attempt > 0) {
                sleep(delay)
                delay = (delay * 2).coerceAtMost(RETRY_MAX_MS)
            }
            val raw = try {
                http(url, body)
            } catch (e: IOException) {
                last = e
                continue
            }
            val first = firstValue(raw)
            if (first is Number) {
                val c = first.toInt()
                if (c == -3) {
                    last = MegaException.of(-3)
                    continue
                }
                if (c < 0) throw MegaException.of(c, loginContext)
            }
            return first
        }
        throw networkError(last)
    }

    private fun firstValue(raw: ByteArray): Any {
        val text = String(raw, UTF_8).trim()
        val v = try {
            JSONTokener(text).nextValue()
        } catch (e: Exception) {
            throw MegaException(MegaException.BAD_RESPONSE, tr("Непонятный ответ MEGA"), e)
        }
        return when (v) {
            is JSONArray -> if (v.length() == 0) throw MegaException(MegaException.BAD_RESPONSE, tr("Пустой ответ MEGA")) else v.get(0)
            is Number -> v
            else -> throw MegaException(MegaException.BAD_RESPONSE, tr("Непонятный ответ MEGA"))
        }
    }

    private fun uploadChunk(url: String, data: ByteArray): ByteArray {
        val resp = transfer(url, data)
        // Ошибка загрузки приходит текстом "-N"; код завершения — 36 байт (v:2) или текст base64.
        if (resp.size in 1..9) {
            val s = String(resp, UTF_8).trim()
            if (s.matches(Regex("-\\d+"))) throw MegaException.of(s.toInt())
        }
        return resp
    }

    /** Передача данных на/с серверов хранения с повторами при сетевых сбоях. */
    private fun transfer(url: String, body: ByteArray?): ByteArray {
        var delay = RETRY_START_MS
        var last: Exception? = null
        for (attempt in 0..TRANSFER_RETRIES) {
            if (attempt > 0) {
                sleep(delay)
                delay = (delay * 2).coerceAtMost(RETRY_MAX_MS)
            }
            try {
                return http(url, body)
            } catch (e: MegaHttpException) {
                if (e.status == 509) {
                    throw MegaException(MegaException.BANDWIDTH, tr("Превышен лимит трафика MEGA, повторите позже"), e)
                }
                last = e
            } catch (e: IOException) {
                last = e
            }
        }
        throw networkError(last)
    }

    private fun networkError(last: Exception?): MegaException = when (last) {
        is MegaException -> last
        is MegaHttpException -> MegaException(MegaException.NETWORK, trf("Сервер MEGA ответил HTTP {0}", last.status), last)
        null -> MegaException(MegaException.NETWORK, tr("Нет связи с MEGA"))
        else -> MegaException(MegaException.NETWORK, trf("Нет связи с MEGA: {0}", last.message), last)
    }

    private fun httpsify(u: String) = if (u.startsWith("http://")) "https://" + u.removePrefix("http://") else u

    /**
     * Код завершения последнего чанка → поле h команды p. С v:2 (как megajs) сервер отдаёт
     * двоичные 36 байт → base64url; старый текстовый вариант (go-mega) передаём как есть.
     */
    private fun completionHandle(token: ByteArray): String {
        val isText = token.size != 36 && token.all {
            val c = it.toInt().toChar()
            c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c == '-' || c == '_'
        }
        return if (isText) String(token, UTF_8) else b64e(token)
    }

    companion object {
        const val API_URL = "https://g.api.mega.co.nz"

        internal const val TYPE_FILE = 0
        internal const val TYPE_FOLDER = 1
        internal const val TYPE_ROOT = 2
        internal const val TYPE_RUBBISH = 4
        /** Скачивание идёт диапазонами не больше этого (память на часть, а не на весь файл). */
        internal const val RANGE_MAX = 4L shl 20

        private const val MAX_RETRIES = 6
        private const val TRANSFER_RETRIES = 4
        private const val RETRY_START_MS = 1000L
        private const val RETRY_MAX_MS = 30_000L

        /** Транспорт по умолчанию: HttpURLConnection + hashcash. */
        val DEFAULT_HTTP: (String, ByteArray?) -> ByteArray = { url, body -> MegaHttp.request(url, body) }
    }
}

/** Узел облака. [mtime] — время создания узла на сервере (ts), секунды. [key] — ключ узла (секрет). */
data class MegaNode(
    val name: String,
    val handle: String,
    val size: Long,
    val mtime: Long,
    val isFolder: Boolean,
    val parent: String = "",
    val key: String = "",
) {
    override fun toString() =
        "MegaNode(name=$name, handle=$handle, size=$size, mtime=$mtime, isFolder=$isFolder, parent=$parent)"
}

/**
 * Сохраняемая сессия: sid + мастер-ключ аккаунта (16 байт). Мастер-ключ даёт доступ ко всем
 * файлам аккаунта — хранить только зашифрованно (Android Keystore).
 */
data class MegaSession(val email: String, val sid: String, val masterKey: ByteArray) {
    init {
        require(masterKey.size == 16) { "masterKey must be 16 bytes" }
        require(sid.isNotEmpty()) { "empty sid" }
    }

    fun toJson(): String =
        JSONObject().put("v", 1).put("email", email).put("sid", sid).put("k", b64e(masterKey)).toString()

    override fun equals(other: Any?): Boolean =
        other is MegaSession && other.email == email && other.sid == sid && other.masterKey.contentEquals(masterKey)

    override fun hashCode(): Int = (email.hashCode() * 31 + sid.hashCode()) * 31 + masterKey.contentHashCode()

    override fun toString() = "MegaSession(email=$email)"

    companion object {
        fun fromJson(json: String): MegaSession {
            val o = try {
                JSONObject(json)
            } catch (e: Exception) {
                throw IllegalArgumentException("bad MegaSession json", e)
            }
            return MegaSession(o.getString("email"), o.getString("sid"), b64d(o.getString("k")))
        }
    }
}

/** Ошибка MEGA. [code] — код API (отрицательный) либо локальный код из компаньона. */
class MegaException(val code: Int, message: String, cause: Throwable? = null) : Exception(message, cause) {
    companion object {
        const val NETWORK = -1000
        const val BAD_RESPONSE = -1001
        const val MAC_MISMATCH = -1002
        const val NOT_LOGGED_IN = -1003
        const val UNSUPPORTED = -1004
        const val HASHCASH = -1005
        const val BANDWIDTH = -1006
        const val KEY_FAILED = -14

        fun of(code: Int, loginContext: Boolean = false): MegaException =
            MegaException(code, describe(code, loginContext))

        fun describe(code: Int, loginContext: Boolean = false): String = when (code) {
            -1 -> tr("Внутренняя ошибка сервера MEGA")
            -2 -> tr("Неверные параметры запроса к MEGA")
            -3 -> tr("MEGA временно перегружен, повторите позже")
            -4 -> tr("Слишком много запросов к MEGA, подождите немного")
            -5 -> tr("Загрузка в MEGA не удалась, начните заново")
            -6 -> tr("Слишком много адресов обращаются к загрузке MEGA")
            -7 -> tr("Фрагмент загрузки вне допустимого диапазона")
            -8 -> tr("Адрес загрузки MEGA устарел, начните заново")
            -9 -> if (loginContext) tr("Неверный email или пароль MEGA") else tr("Не найдено в MEGA (файл, папка или пользователь)")
            -10 -> tr("Недопустимое перемещение (циклическая ссылка)")
            -11 -> tr("Нет доступа в MEGA")
            -12 -> tr("Объект в MEGA уже существует")
            -13 -> tr("Ресурс MEGA недоступен (не завершён)")
            -14 -> tr("Ошибка расшифровки данных MEGA")
            -15 -> tr("Сессия MEGA недействительна или истекла — войдите заново")
            -16 -> tr("Учётная запись MEGA заблокирована")
            -17 -> tr("Превышена квота MEGA")
            -18 -> tr("Ресурс MEGA временно недоступен, повторите позже")
            -19 -> tr("Слишком много подключений к MEGA")
            -20 -> tr("Не удалось записать файл")
            -21 -> tr("Не удалось прочитать файл")
            -22 -> tr("Неверный ключ приложения MEGA")
            -23 -> tr("Ошибка проверки SSL")
            -24 -> tr("Недостаточно места в облаке MEGA")
            -25 -> tr("Операция MEGA отменена (rolled back)")
            -26 -> tr("Нужен код двухфакторной аутентификации (2FA) MEGA или введённый код неверен")
            -27 -> tr("Действие доступно только владельцу бизнес-аккаунта MEGA")
            -28 -> tr("Бизнес-аккаунт MEGA просрочен")
            -29 -> tr("Облако MEGA переполнено: доступ ограничен до освобождения места")
            else -> trf("Ошибка MEGA {0}", code)
        }
    }
}

/** HTTP-статус, отличный от 2xx. */
class MegaHttpException(val status: Int, message: String) : IOException(message)

/** Транспорт по умолчанию на HttpURLConnection. */
internal object MegaHttp {
    private const val CONNECT_TIMEOUT_MS = 20_000
    private const val READ_TIMEOUT_MS = 120_000

    fun request(url: String, body: ByteArray?): ByteArray {
        var hashcash: String? = null
        while (true) {
            val conn = URL(url).openConnection() as HttpURLConnection
            try {
                conn.connectTimeout = CONNECT_TIMEOUT_MS
                conn.readTimeout = READ_TIMEOUT_MS
                conn.useCaches = false
                conn.setRequestProperty("User-Agent", "keeper-android")
                hashcash?.let { conn.setRequestProperty("X-Hashcash", it) }
                if (body != null) {
                    conn.requestMethod = "POST"
                    conn.doOutput = true
                    conn.setRequestProperty(
                        "Content-Type",
                        if (url.contains("/cs?")) "application/json" else "application/octet-stream",
                    )
                    conn.setFixedLengthStreamingMode(body.size)
                    conn.outputStream.use { it.write(body) }
                } else {
                    conn.requestMethod = "GET"
                }
                val status = conn.responseCode
                if (status == 402 && hashcash == null) {
                    val challenge = conn.getHeaderField("X-Hashcash")
                    drain(conn.errorStream)
                    if (challenge != null) {
                        hashcash = MegaCrypto.solveHashcash(challenge)
                        continue // тот же URL (тот же id) с решением в заголовке
                    }
                    throw MegaHttpException(402, tr("MEGA требует hashcash, но не прислал вызов"))
                }
                if (status !in 200..299) {
                    drain(conn.errorStream)
                    throw MegaHttpException(status, "HTTP $status")
                }
                return conn.inputStream.use { it.readBytes() }
            } catch (e: IOException) {
                conn.disconnect()
                throw e
            }
        }
    }

    private fun drain(s: InputStream?) {
        try { s?.use { it.readBytes() } } catch (_: IOException) {}
    }
}
