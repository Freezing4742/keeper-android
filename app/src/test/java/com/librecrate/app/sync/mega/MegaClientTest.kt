package com.librecrate.app.sync.mega

import com.librecrate.app.sync.mega.MegaCrypto.b64d
import com.librecrate.app.sync.mega.MegaCrypto.b64e
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.math.BigInteger
import java.nio.charset.StandardCharsets.UTF_8
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.interfaces.RSAPrivateCrtKey
import java.security.interfaces.RSAPublicKey

/**
 * Без сети. Эталонные значения:
 *  - prepareKey/stringhash/AES-CBC/шифрование файла/verify — из тестов megajs (файлы test/…test.mjs);
 *  - границы чанков — из go-mega utils_test.go;
 *  - PBKDF2, uh для UTF-8 пароля, MAC 1.5 МБ, атрибуты, hashcash — посчитаны кодом megajs
 *    (lib/crypto/aes.mjs, generateHashcashToken) под node; PBKDF2 дополнительно — Python hashlib.
 */
class MegaClientTest {

    // ------------------------------------------------------------ helpers

    /** testBuffer из megajs: (start + i*step) % 255. */
    private fun tb(size: Int, start: Int = 0, step: Int = 1) = ByteArray(size) { ((start + it * step) % 255).toByte() }

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    private fun unhex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    private fun sha1(b: ByteArray) = hex(MessageDigest.getInstance("SHA-1").digest(b))

    private inline fun expectMega(code: Int, block: () -> Unit): MegaException {
        try {
            block()
        } catch (e: MegaException) {
            assertEquals("code (${e.message})", code, e.code)
            return e
        }
        fail("expected MegaException $code")
        throw AssertionError()
    }

    // ------------------------------------------------------------ base64url

    @Test fun base64url() {
        assertEquals("", b64e(ByteArray(0)))
        assertEquals("Zg", b64e("f".toByteArray()))
        assertEquals("Zm8", b64e("fo".toByteArray()))
        assertEquals("Zm9v", b64e("foo".toByteArray()))
        assertEquals("-_8", b64e(byteArrayOf(0xfb.toByte(), 0xff.toByte())))
        assertArrayEquals(byteArrayOf(0xfb.toByte(), 0xff.toByte()), b64d("-_8"))
        assertArrayEquals(byteArrayOf(0xfb.toByte(), 0xff.toByte()), b64d("+/8="))   // обычный алфавит и '='
        assertArrayEquals("foo".toByteArray(), b64d("Zm9v\n"))
        val r = MegaCrypto.randomBytes(1000)
        assertArrayEquals(r, b64d(b64e(r)))
        expectMega(MegaException.BAD_RESPONSE) { b64d("A") }
    }

    // ------------------------------------------------------------ вход: v1 и v2

    @Test fun prepareKeyMegajsVectors() {
        assertEquals("c4589a459956887caf0b408635c3c03b", hex(MegaCrypto.prepareKey(tb(8))))
        assertEquals("59930b1c55d783ac77df4c4ff261b0f1", hex(MegaCrypto.prepareKey(tb(10))))
        assertEquals("83bd84689f057f9ed9834b3ecb81d80e", hex(MegaCrypto.prepareKey(tb(64))))
        assertEquals("0b8351e24e9b7e2f2a9b58dd48aacc2e", hex(MegaCrypto.prepareKey("Пароль-Test 123".toByteArray(UTF_8))))
    }

    @Test fun stringhashMegajsVectors() {
        val key = MegaCrypto.prepareKey(tb(8))
        assertEquals("9e791646c66840b5", hex(MegaCrypto.stringhash(tb(10), key)))
        assertEquals("6ba07aca224e84a4", hex(MegaCrypto.stringhash(tb(16), key)))
        assertEquals("6a1e6c5539c0ed48", hex(MegaCrypto.stringhash(tb(32), key)))
        val pk = MegaCrypto.prepareKey("Пароль-Test 123".toByteArray(UTF_8))
        assertEquals("Ru62rlxSUqU", b64e(MegaCrypto.stringhash("user@example.com".toByteArray(), pk)))
    }

    @Test fun pbkdf2V2() {
        val salt = tb(32, 5, 3)
        assertEquals("BQgLDhEUFxodICMmKSwvMjU4Oz5BREdKTVBTVllcX2I", b64e(salt))
        assertEquals(
            "4d731e3961c45ecc43681531381cd8a6595f7e6b6381915fb0e0005c8b377c09",
            hex(MegaCrypto.pbkdf2Sha512("Пароль-Test 123".toByteArray(UTF_8), salt, 100000, 32)),
        )
        // RFC-подобный известный вектор PBKDF2-HMAC-SHA512 ("password","salt",1,64)
        assertEquals(
            "867f70cf1ade02cff3752599a3a53dc4af34c7a669815ae5d513554e1c8cf252" +
                "c02d470a285a0501bad999bfe943c08f050235d7d68b1da55e63f73b60a57fce",
            hex(MegaCrypto.pbkdf2Sha512("password".toByteArray(), "salt".toByteArray(), 1, 64)),
        )
    }

    // ------------------------------------------------------------ AES / атрибуты

    @Test fun aesCbcMegajsVector() {
        val enc = MegaCrypto.cbcEncrypt(tb(16), tb(160))
        assertEquals("cd9a7168ec42cb0cc1f2a18575ff7794b4b5a95d", sha1(enc))
        assertArrayEquals(tb(160), MegaCrypto.cbcDecrypt(tb(16), enc))
    }

    @Test fun attributes() {
        val key = tb(16, 9, 5)
        // зашифровано packAttributes + encryptCBC из megajs
        val fromMegajs = "vW3H3VxB82hVNI27eFenoHUSx1BGxWNsmmxELpOg0ZBBTZUuYpZ-cwolaBRapjvV"
        assertEquals("Документ 1.pdf", MegaCrypto.decryptAttr(key, fromMegajs)!!.getString("n"))
        val ours = MegaCrypto.encryptAttr(key, JSONObject().put("n", "Документ 1.pdf"))
        assertEquals(fromMegajs, ours)
        assertEquals(0, b64d(ours).size % 16)
        assertTrue(String(MegaCrypto.cbcDecrypt(key, b64d(ours)), UTF_8).startsWith("MEGA{\"n\":"))
        // чужой ключ / мусор → null
        assertNull(MegaCrypto.decryptAttr(tb(16, 1, 1), fromMegajs))
        assertNull(MegaCrypto.decryptAttr(key, "AAAA"))
        assertNull(MegaCrypto.decryptAttr(key, ""))
        // хвостовой мусор после JSON — как regex-откат go-mega
        val dirty = MegaCrypto.padTo("MEGA{\"n\":\"x\"}junk".toByteArray(), 16)
        assertEquals("x", MegaCrypto.decryptAttr(key, b64e(MegaCrypto.cbcEncrypt(key, dirty)))!!.getString("n"))
    }

    // ------------------------------------------------------------ чанки и MAC

    @Test fun chunkSizesGoMegaVectors() {
        val k = 1024L
        fun c(vararg p: Pair<Long, Long>) = p.map { it.first to it.second.toInt() }
        assertEquals(emptyList<Pair<Long, Int>>(), MegaCrypto.chunkSizes(0))
        assertEquals(c(0L to 1L), MegaCrypto.chunkSizes(1))
        assertEquals(c(0L to 128 * k - 1), MegaCrypto.chunkSizes(128 * k - 1))
        assertEquals(c(0L to 128 * k), MegaCrypto.chunkSizes(128 * k))
        assertEquals(c(0L to 128 * k, 128 * k to 1L), MegaCrypto.chunkSizes(128 * k + 1))
        assertEquals(c(0L to 128 * k, 128 * k to 256 * k - 1), MegaCrypto.chunkSizes(384 * k - 1))
        assertEquals(c(0L to 128 * k, 128 * k to 256 * k, 384 * k to 1L), MegaCrypto.chunkSizes(384 * k + 1))
        assertEquals(
            c(
                0L to 128 * k, 128 * k to 256 * k, 384 * k to 384 * k, 768 * k to 512 * k, 1280 * k to 640 * k,
                1920 * k to 768 * k, 2688 * k to 896 * k, 3584 * k to 1024 * k, 4608 * k to 512 * k,
            ),
            MegaCrypto.chunkSizes(5 * k * k),
        )
        val ten = MegaCrypto.chunkSizes(10 * k * k)
        assertEquals(14, ten.size)
        assertEquals(9728 * k to (512 * k).toInt(), ten.last())
        assertEquals(8704 * k to (1024 * k).toInt(), ten[12])
    }

    @Test fun encryptFileMegajsVector() {
        // megajs crypto-stream.test: key = testBuffer(24,100,7), data = testBuffer(151511)
        val key24 = tb(24, 100, 7)
        val data = tb(151511)
        val enc = MegaCrypto.encryptFile(key24.copyOfRange(0, 16), key24.copyOfRange(16, 24), data)
        assertEquals("b0b0909070707093e957d163217c2f3fd4dbe2e9f0f7fe0675f47bd299c3e9f2", hex(enc.nodeKey))
        assertEquals("addb96c07ac4e6b66316b81530256c911b0b49d1", sha1(enc.data))
        assertArrayEquals(data, MegaCrypto.decryptFile(enc.nodeKey, enc.data))
        // испорченный байт MAC → отказ
        val badKey = enc.nodeKey.copyOf().also { it[31] = (it[31].toInt() xor 1).toByte() }
        expectMega(MegaException.MAC_MISMATCH) { MegaCrypto.decryptFile(badKey, enc.data) }
        // испорченные данные → отказ
        val badData = enc.data.copyOf().also { it[100000] = (it[100000].toInt() xor 0x40).toByte() }
        expectMega(MegaException.MAC_MISMATCH) { MegaCrypto.decryptFile(enc.nodeKey, badData) }
    }

    @Test fun verifyMegajsVector() {
        // megajs verify.test: ключ из нулей + nonce, MAC = 671427db245c00c7
        val nodeKey = b64d("AAAAAAAAAABnFCfbJFwAxwAAAAAAAAAAZxQn2yRcAMc")
        val aes = MegaCrypto.fileAesKey(nodeKey)
        val mac = MegaCrypto.fileMac(aes, nodeKey.copyOfRange(16, 24), tb(151511))
        assertEquals("671427db245c00c7", hex(mac))
    }

    @Test fun multiChunkMacVector() {
        // 1 500 000 байт = 7 чанков; значения из MAC/CTR megajs
        val key24 = tb(24, 100, 7)
        val data = tb(1500000, 3, 11)
        val key = key24.copyOfRange(0, 16)
        val nonce = key24.copyOfRange(16, 24)
        assertEquals("d35e6860487c031a", hex(MegaCrypto.fileMac(key, nonce, data)))
        val enc = MegaCrypto.encryptFile(key, nonce, data)
        assertEquals("41bb4a0dfa4dae1f28a3d15d43a3183bc285a370", sha1(enc.data))
        assertArrayEquals(data, MegaCrypto.decryptFile(enc.nodeKey, enc.data))
    }

    @Test fun roundTripVariousSizes() {
        for (size in intArrayOf(0, 1, 15, 16, 17, 131072, 131073, 393216, 1048577, 3_000_001)) {
            val data = MegaCrypto.randomBytes(size)
            val enc = MegaCrypto.encryptFile(MegaCrypto.randomBytes(16), MegaCrypto.randomBytes(8), data)
            assertEquals(size, enc.data.size)
            assertArrayEquals("size $size", data, MegaCrypto.decryptFile(enc.nodeKey, enc.data))
        }
    }

    // ------------------------------------------------------------ hashcash

    @Test fun hashcashMatchesMegajs() {
        val tok = b64e(tb(48, 17, 13))
        assertEquals("ER4rOEVSX2x5hpOgrbrH1OHu-wkWIzA9SldkcX6LmKWyv8zZ5vMBDhsoNUJPXGl2", tok)
        val answer = MegaCrypto.solveHashcash("1:200:1733400000:$tok")
        assertEquals("1:$tok:LQAAAA", answer)
        // независимая проверка условия
        val buf = ByteArray(4 + 262144 * 48)
        System.arraycopy(b64d("LQAAAA"), 0, buf, 0, 4)
        for (i in 0 until 262144) System.arraycopy(tb(48, 17, 13), 0, buf, 4 + i * 48, 48)
        val h = MessageDigest.getInstance("SHA-256").digest(buf)
        val v = BigInteger(1, h.copyOf(4)).toLong()
        assertTrue(v <= (17L shl 24))
        expectMega(MegaException.HASHCASH) { MegaCrypto.solveHashcash("2:200:0:$tok") }
    }

    // ------------------------------------------------------------ фальшивый сервер MEGA

    private class Account(val email: String, val password: String, val version: Int, val mfa: String? = null)

    /**
     * Мини-эмулятор MEGA в памяти: хранит узлы как сервер (непрозрачные k/a), шифротекст файлов,
     * проверяет uh и mfa, умеет отвечать -3 из очереди.
     */
    private class FakeMega(val acc: Account) {
        val userHandle = "UsEr1234"
        val masterKey = MegaCrypto.randomBytes(16)
        val requests = ArrayList<JSONObject>()
        val urls = ArrayList<String>()
        val apiErrors = ArrayDeque<Int>()
        val nodes = LinkedHashMap<String, JSONObject>()
        val blobs = HashMap<String, ByteArray>()
        var expectedSid = ""
        private var csid = ""
        private var privk = ""
        private var uploadSize = 0L
        private val uploadParts = java.util.TreeMap<Long, ByteArray>()
        private val tokens = HashMap<String, ByteArray>()
        private var counter = 0
        private var ts = 1_700_000_000L
        val salt = MegaCrypto.randomBytes(32)

        init {
            nodes["RootHndl"] = JSONObject().put("h", "RootHndl").put("p", "").put("u", userHandle).put("t", 2).put("a", "").put("k", "").put("ts", 1)
            nodes["TrshHndl"] = JSONObject().put("h", "TrshHndl").put("p", "").put("u", userHandle).put("t", 4).put("a", "").put("k", "").put("ts", 1)
            // RSA-ключ аккаунта и csid
            val kpg = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }
            val kp = kpg.generateKeyPair()
            val pk = kp.private as RSAPrivateCrtKey
            val pub = kp.public as RSAPublicKey
            val privPlain = mpi(pk.primeP) + mpi(pk.primeQ) + mpi(pk.privateExponent) + mpi(pk.crtCoefficient)
            privk = b64e(MegaCrypto.ecbEncrypt(masterKey, MegaCrypto.padTo(privPlain, 16)))
            val sidPlain = MegaCrypto.randomBytes(64).also { it[0] = 0x5a }
            expectedSid = b64e(sidPlain.copyOf(43))
            csid = b64e(mpi(BigInteger(1, sidPlain).modPow(pub.publicExponent, pub.modulus)))
        }

        fun mpi(x: BigInteger): ByteArray {
            var b = x.toByteArray()
            if (b[0] == 0.toByte()) b = b.copyOfRange(1, b.size)
            val bits = x.bitLength()
            return byteArrayOf((bits shr 8).toByte(), bits.toByte()) + b
        }

        fun passKeyAndUh(): Pair<ByteArray, String> = when (acc.version) {
            1 -> {
                val pk = MegaCrypto.prepareKey(acc.password.toByteArray(UTF_8))
                pk to b64e(MegaCrypto.stringhash(acc.email.lowercase().toByteArray(), pk))
            }
            else -> {
                val dk = MegaCrypto.pbkdf2Sha512(acc.password.toByteArray(UTF_8), salt, 100000, 32)
                dk.copyOf(16) to b64e(dk.copyOfRange(16, 32))
            }
        }

        private fun newHandle() = "N%07d".format(++counter)

        fun http(url: String, body: ByteArray?): ByteArray {
            urls += url
            return when {
                url.startsWith("https://api.fake/cs?") -> {
                    val cmd = JSONArray(String(body!!, UTF_8)).getJSONObject(0)
                    requests += cmd
                    apiErrors.removeFirstOrNull()?.let { return it.toString().toByteArray() }
                    val res = handle(cmd)
                    JSONArray().put(res).toString().toByteArray(UTF_8)
                }
                url.startsWith("https://ul.fake/") -> {
                    uploadParts[url.substringAfterLast('/').toLong()] = body!!
                    if (uploadParts.values.sumOf { it.size.toLong() } == uploadSize) {
                        val token = MegaCrypto.randomBytes(36)
                        tokens[b64e(token)] = uploadParts.values.fold(ByteArray(0)) { a, b -> a + b }
                        token
                    } else ByteArray(0)
                }
                url.startsWith("https://dl.fake/") -> {
                    val h = url.removePrefix("https://dl.fake/").substringBefore('/')
                    val range = url.substringAfterLast('/').split('-').map { it.toInt() }
                    blobs.getValue(h).copyOfRange(range[0], range[1] + 1)
                }
                else -> throw java.io.IOException("unexpected url $url")
            }
        }

        private fun handle(cmd: JSONObject): Any { return when (cmd.getString("a")) {
            "us0" -> if (acc.version == 1) JSONObject().put("v", 1) else JSONObject().put("v", 2).put("s", b64e(salt))
            "us" -> {
                val (passKey, uh) = passKeyAndUh()
                when {
                    cmd.getString("user") != acc.email.lowercase() || cmd.getString("uh") != uh -> -9
                    acc.mfa != null && cmd.optString("mfa") != acc.mfa -> -26
                    else -> JSONObject()
                        .put("k", b64e(MegaCrypto.ecbEncrypt(passKey, masterKey)))
                        .put("privk", privk).put("csid", csid).put("u", userHandle).put("ach", 1)
                }
            }
            "f" -> JSONObject().put("f", JSONArray(nodes.values.toList())).put("ok", JSONArray()).put("sn", "SN")
            "p" -> {
                val n = cmd.getJSONArray("n").getJSONObject(0)
                val h = newHandle()
                var size = 0L
                if (n.getInt("t") == 0) {
                    val blob = tokens.remove(n.getString("h")) ?: return -9
                    blobs[h] = blob
                    size = blob.size.toLong()
                }
                val node = JSONObject().put("h", h).put("p", cmd.getString("t")).put("u", userHandle)
                    .put("t", n.getInt("t")).put("a", n.getString("a")).put("k", "$userHandle:${n.getString("k")}")
                    .put("ts", ts++)
                if (n.getInt("t") == 0) node.put("s", size)
                nodes[h] = node
                JSONObject().put("f", JSONArray().put(node))
            }
            "d" -> if (nodes.remove(cmd.getString("n")) != null) 0 else -9
            "m" -> nodes[cmd.getString("n")]?.let { it.put("p", cmd.getString("t")); 0 } ?: -9
            "u" -> {
                uploadSize = cmd.getLong("s"); uploadParts.clear()
                JSONObject().put("p", "http://ul.fake/ul${counter}")
            }
            "g" -> {
                val node = nodes[cmd.getString("n")]
                if (node == null) JSONObject().put("e", -9)
                else JSONObject().put("s", node.optLong("s")).put("at", node.getString("a")).put("g", "https://dl.fake/${node.getString("h")}")
            }
            "uq" -> JSONObject().put("cstrg", 123456789L).put("mstrg", 21474836480L).put("caxfer", 0)
            "sml" -> 0
            else -> -2
        } }
    }

    private fun client(fake: FakeMega, sleeps: MutableList<Long> = ArrayList()) =
        MegaClient(http = fake::http, sleep = { sleeps += it }, apiUrl = "https://api.fake")

    // ------------------------------------------------------------ сценарии

    @Test fun loginV1() {
        val fake = FakeMega(Account("User@Example.com", "Пароль-Test 123", 1))
        val c = client(fake)
        val s = c.login("User@Example.com", "Пароль-Test 123")
        assertEquals("Ru62rlxSUqU", fake.requests[1].getString("uh")) // эталон из megajs
        assertFalse(fake.requests[1].has("mfa"))
        assertEquals("user@example.com", s.email)
        assertEquals(fake.expectedSid, s.sid)
        assertArrayEquals(fake.masterKey, s.masterKey)
        assertTrue(c.isLoggedIn)
        assertEquals(123456789L to 21474836480L, c.quota())
        assertTrue(fake.urls.last().endsWith("&sid=${fake.expectedSid}"))
        // id последовательные
        val ids = fake.urls.map { it.substringAfter("id=").substringBefore('&').toLong() }
        assertEquals(listOf(ids[0], ids[0] + 1, ids[0] + 2), ids)
        assertFalse(fake.urls[0].contains("sid="))
    }

    @Test fun loginV2() {
        val fake = FakeMega(Account("v2@example.com", "Пароль-Test 123", 2))
        val c = client(fake)
        val s = c.login("v2@example.com", "Пароль-Test 123")
        val dk = MegaCrypto.pbkdf2Sha512("Пароль-Test 123".toByteArray(UTF_8), fake.salt, 100000, 32)
        assertEquals(b64e(dk.copyOfRange(16, 32)), fake.requests[1].getString("uh"))
        assertEquals(fake.expectedSid, s.sid)
        assertArrayEquals(fake.masterKey, s.masterKey)
    }

    @Test fun wrongPasswordAndTwoFactor() {
        val fake = FakeMega(Account("a@b.c", "secret", 2, mfa = "123456"))
        val c = client(fake)
        val e1 = expectMega(-9) { c.login("a@b.c", "wrong") }
        assertEquals("Неверный email или пароль MEGA", e1.message)
        val e2 = expectMega(-26) { c.login("a@b.c", "secret") }
        assertTrue(e2.message!!.contains("2FA"))
        assertFalse(c.isLoggedIn)
        val s = c.login("a@b.c", "secret", "123 456")
        assertEquals("123456", fake.requests.last().getString("mfa"))
        assertEquals(fake.expectedSid, s.sid)
    }

    @Test fun retryOnEagainKeepsId() {
        val fake = FakeMega(Account("a@b.c", "pw", 1))
        val sleeps = ArrayList<Long>()
        val c = client(fake, sleeps)
        c.login("a@b.c", "pw")
        fake.urls.clear()
        fake.apiErrors.addAll(listOf(-3, -3))
        assertEquals(123456789L to 21474836480L, c.quota())
        assertEquals(listOf(1000L, 2000L), sleeps)
        assertEquals(3, fake.urls.size)
        assertEquals(1, fake.urls.toSet().size) // тот же id при повторе
        // постоянная -3 → исключение после всех попыток
        repeat(10) { fake.apiErrors.add(-3) }
        expectMega(-3) { c.quota() }
        // прочие ошибки — сразу, с русским текстом
        fake.apiErrors.add(-15)
        val e = expectMega(-15) { c.quota() }
        assertTrue(e.message!!.contains("войдите заново"))
        fake.apiErrors.add(-16)
        assertEquals("Учётная запись MEGA заблокирована", expectMega(-16) { c.quota() }.message)
    }

    @Test fun notLoggedIn() {
        val fake = FakeMega(Account("a@b.c", "pw", 1))
        expectMega(MegaException.NOT_LOGGED_IN) { client(fake).list("RootHndl") }
        assertTrue(fake.urls.isEmpty())
    }

    @Test fun foldersUploadReplaceDownload() {
        val fake = FakeMega(Account("a@b.c", "pw", 2))
        val c = client(fake)
        c.login("a@b.c", "pw")

        val folder = c.ensureFolder("Хранитель")
        // запрос создания папки: ключ шифрован мастер-ключом, имя — в атрибутах
        val p = fake.requests.last { it.getString("a") == "p" }
        assertEquals("RootHndl", p.getString("t"))
        val n = p.getJSONArray("n").getJSONObject(0)
        assertEquals(1, n.getInt("t"))
        assertEquals("xxxxxxxx", n.getString("h"))
        assertEquals(10, p.getString("i").length)
        val folderKey = MegaCrypto.ecbDecrypt(fake.masterKey, b64d(n.getString("k")))
        assertEquals("Хранитель", MegaCrypto.decryptAttr(folderKey, n.getString("a"))!!.getString("n"))

        // повторный вызов не создаёт новую папку; вложенный путь — создаёт только недостающее
        val pCount = fake.requests.count { it.getString("a") == "p" }
        assertEquals(folder, c.ensureFolder("/Хранитель/"))
        assertEquals(pCount, fake.requests.count { it.getString("a") == "p" })
        val sub = c.ensureFolder("Хранитель/Архив")
        assertEquals(pCount + 1, fake.requests.count { it.getString("a") == "p" })
        assertEquals(folder, fake.nodes[sub]!!.getString("p"))

        val data1 = MegaCrypto.randomBytes(700_003)
        val node1 = c.upload(folder, "паспорт.pdf.enc", data1)
        assertEquals("паспорт.pdf.enc", node1.name)
        assertEquals(700_003L, node1.size)
        assertFalse(node1.isFolder)
        val u = fake.requests.last { it.getString("a") == "u" }
        assertEquals(2, u.getInt("ssl"))
        assertEquals(2, u.getInt("v"))
        // загрузка пошла по https и по стандартным границам чанков
        val ulPositions = fake.urls.filter { it.startsWith("https://ul.fake/") }.map { it.substringAfterLast('/').toLong() }
        assertEquals(MegaCrypto.chunkSizes(700_003).map { it.first }, ulPositions)

        assertArrayEquals(data1, c.download(node1))

        // замена: новый файл, старый удалён
        val data2 = "вторая версия".toByteArray(UTF_8)
        val node2 = c.upload(folder, "паспорт.pdf.enc", data2)
        assertTrue(fake.requests.any { it.getString("a") == "d" && it.getString("n") == node1.handle })
        val listed = c.list(folder)
        assertEquals(listOf("Архив", "паспорт.pdf.enc"), listed.map { it.name })
        val f = listed.single { !it.isFolder }
        assertEquals(node2.handle, f.handle)
        assertEquals(data2.size.toLong(), f.size)
        assertArrayEquals(data2, c.download(f))
        assertTrue(listed.single { it.isFolder }.isFolder)

        // пустой файл
        val empty = c.upload(folder, "empty", ByteArray(0))
        assertEquals(0, c.download(empty).size)

        // испорченный шифротекст на сервере → MAC
        fake.blobs[f.handle]!![3] = (fake.blobs[f.handle]!![3].toInt() xor 1).toByte()
        expectMega(MegaException.MAC_MISMATCH) { c.download(f) }

        // удаление
        c.delete(empty.handle)
        assertNull(c.list(folder).firstOrNull { it.name == "empty" })
        expectMega(-9) { c.delete("nonexist") }
    }

    @Test fun macStreamAndCtrAtMatchWholeFile() {
        val key = MegaCrypto.randomBytes(16); val nonce = MegaCrypto.randomBytes(8)
        for (size in listOf(0, 15, 131_072, 1_179_648 + 33, 3_500_017)) {
            val data = MegaCrypto.randomBytes(size)
            val ms = MegaCrypto.MacStream(key, nonce)
            for ((pos, sz) in MegaCrypto.chunkSizes(size.toLong())) ms.addChunk(data, pos.toInt(), sz)
            assertArrayEquals("MAC, размер $size", MegaCrypto.fileMac(key, nonce, data), ms.finish())
        }
        val data = MegaCrypto.randomBytes(2_000_000)
        val full = MegaCrypto.ctr(key, nonce, data)
        val pos = 1_179_648
        assertArrayEquals(full.copyOfRange(pos, pos + 70_001), MegaCrypto.ctrAt(key, nonce, pos.toLong(), data.copyOfRange(pos, pos + 70_001)))
    }

    @Test fun streamingUploadDownloadReplace() {
        val fake = FakeMega(Account("a@b.c", "pw", 2))
        val c = client(fake)
        c.login("a@b.c", "pw")
        val folder = c.openFolder("Хранитель")
        assertEquals(folder.handle, c.ensureFolder("Хранитель"))
        val data = MegaCrypto.randomBytes(9_437_201) // больше двух диапазонов скачивания
        val src = java.io.File.createTempFile("keeper", ".src").apply { writeBytes(data); deleteOnExit() }
        val node = c.uploadFile(folder, "vault-a.lcv", src, emptyList())
        assertEquals(data.size.toLong(), node.size)
        assertArrayEquals(data, c.download(node)) // совместимо с обычным скачиванием

        val out = java.io.File.createTempFile("keeper", ".out").apply { deleteOnExit() }
        val before = fake.urls.size
        c.downloadToFile(node, out)
        assertArrayEquals(data, out.readBytes())
        // скачивание шло диапазонами не больше RANGE_MAX
        val ranges = fake.urls.drop(before).filter { it.startsWith("https://dl.fake/") }.map { it.substringAfterLast('/').split('-').map(String::toLong) }
        assertTrue(ranges.size >= 3)
        assertTrue(ranges.all { (a, b) -> b - a + 1 <= MegaClient.RANGE_MAX })

        // замена: прежняя версия уходит в корзину MEGA (команда m), в папке остаётся только новая
        val f2 = c.openFolder("Хранитель")
        val node2 = c.uploadFile(f2, "vault-a.lcv", src, f2.children.filter { it.name == "vault-a.lcv" })
        assertTrue(fake.requests.any { it.getString("a") == "m" && it.getString("n") == node.handle && it.getString("t") == "TrshHndl" })
        val after = c.openFolder("Хранитель")
        assertEquals(listOf(node2.handle), after.children.filter { it.name == "vault-a.lcv" }.map { it.handle })
        assertEquals(listOf(node.handle), after.rubbishChildren.filter { it.name == "vault-a.lcv" }.map { it.handle })
        // в корзине держим не больше двух старых копий: третья замена удаляет самую старую насовсем
        c.uploadFile(after, "vault-a.lcv", src, after.children.filter { it.name == "vault-a.lcv" })
        val f3 = c.openFolder("Хранитель")
        c.uploadFile(f3, "vault-a.lcv", src, f3.children.filter { it.name == "vault-a.lcv" })
        assertTrue(c.openFolder("Хранитель").rubbishChildren.count { it.name == "vault-a.lcv" } <= 2)

        // порча на сервере: MAC не сходится, частичный файл удалён
        val last = c.openFolder("Хранитель").children.single { it.name == "vault-a.lcv" }
        fake.blobs[last.handle]!![5] = (fake.blobs[last.handle]!![5].toInt() xor 1).toByte()
        expectMega(MegaException.MAC_MISMATCH) { c.downloadToFile(last, out) }
        assertFalse(out.exists())
    }

    @Test fun listSkipsUndecryptableAndForeignNodes() {
        val fake = FakeMega(Account("a@b.c", "pw", 1))
        val c = client(fake)
        c.login("a@b.c", "pw")
        val folder = c.ensureFolder("X")
        // узел с чужим ключом и узел с двумя вариантами ключа (верный — второй)
        val goodKey = MegaCrypto.randomBytes(16)
        val goodAttr = MegaCrypto.encryptAttr(goodKey, JSONObject().put("n", "ok"))
        val goodK = b64e(MegaCrypto.ecbEncrypt(fake.masterKey, goodKey))
        val badK = b64e(MegaCrypto.randomBytes(16))
        fake.nodes["Bad00001"] = JSONObject().put("h", "Bad00001").put("p", folder).put("u", "Other123").put("t", 1)
            .put("a", goodAttr).put("k", "Other123:$badK").put("ts", 5)
        fake.nodes["Two00001"] = JSONObject().put("h", "Two00001").put("p", folder).put("u", fake.userHandle).put("t", 1)
            .put("a", goodAttr).put("k", "ShAr1234:$badK/${fake.userHandle}:$goodK").put("ts", 6)
        val list = c.list(folder)
        assertEquals(listOf("Two00001"), list.map { it.handle })
        assertEquals("ok", list[0].name)
        assertEquals(6L, list[0].mtime)
    }

    @Test fun sessionJsonResumeLogout() {
        val fake = FakeMega(Account("a@b.c", "pw", 1))
        val s = client(fake).login("a@b.c", "pw")
        val json = s.toJson()
        assertFalse(s.toString().contains(s.sid))
        val back = MegaSession.fromJson(json)
        assertEquals(s, back)
        assertArrayEquals(s.masterKey, back.masterKey)

        fake.urls.clear()
        val c2 = client(fake)
        c2.resume(back)
        assertTrue(fake.urls.isEmpty()) // resume без сети
        assertNotNull(c2.ensureFolder("Хранитель"))
        assertTrue(fake.urls.all { it.contains("&sid=${s.sid}") })
        c2.logout()
        assertEquals("sml", fake.requests.last().getString("a"))
        assertFalse(c2.isLoggedIn)
        assertArrayEquals(s.masterKey, back.masterKey) // logout не портит сохранённую сессию
        expectMega(MegaException.NOT_LOGGED_IN) { c2.quota() }
    }

    @Test fun badResponses() {
        val c = MegaClient(http = { _, _ -> "<html>".toByteArray() }, sleep = {}, apiUrl = "https://api.fake")
        expectMega(MegaException.BAD_RESPONSE) { c.login("a@b.c", "x") }
        var calls = 0
        val c2 = MegaClient(http = { _, _ -> calls++; throw java.io.IOException("offline") }, sleep = {}, apiUrl = "https://api.fake")
        val e = expectMega(MegaException.NETWORK) { c2.login("a@b.c", "x") }
        assertTrue(e.message!!.contains("offline"))
        assertEquals(7, calls)
    }
}
