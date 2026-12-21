package com.librecrate.app.keeper

import org.json.JSONObject

/**
 * Какие чужие копии в MEGA сливать и нужен ли пароль — без сети и Android (проверяется юнит-тестами).
 *
 *  - seen    — имя копии → handle последней УСПЕШНО слитой версии (только слитые);
 *  - skipped — имя копии → handle и время версии, которая не открылась текущим паролем.
 *
 * Пропущенная копия не качается снова, пока её handle тот же и пароль здесь не менялся (при смене пароля skipped
 * очищается). Пароль просим, пока в папке есть пропущенная копия новее всех слитых чужих копий (пароль, похоже,
 * сменили на другом устройстве). Записи о копиях, которых в папке больше нет или которые обновились, убираются.
 */
object SyncPlan {
    data class Copy(val name: String, val handle: String, val mtime: Long)
    data class Skip(val handle: String, val mtime: Long)

    fun parseSeen(s: String?): MutableMap<String, String> = runCatching {
        val j = JSONObject(s ?: "{}"); j.keys().asSequence().associateWith { j.optString(it) }.toMutableMap()
    }.getOrDefault(mutableMapOf())

    fun seenJson(m: Map<String, String>): String = JSONObject().apply { m.forEach { (k, v) -> put(k, v) } }.toString()

    fun parseSkipped(s: String?): MutableMap<String, Skip> = runCatching {
        val j = JSONObject(s ?: "{}")
        j.keys().asSequence().mapNotNull { k ->
            // прежний вид (1.3 до правки): имя → handle
            val o = j.optJSONObject(k)
            if (o != null) k to Skip(o.optString("h"), o.optLong("t")) else j.optString(k).takeIf { it.isNotEmpty() }?.let { k to Skip(it, 0) }
        }.toMap().toMutableMap()
    }.getOrDefault(mutableMapOf())

    fun skippedJson(m: Map<String, Skip>): String =
        JSONObject().apply { m.forEach { (k, v) -> put(k, JSONObject().put("h", v.handle).put("t", v.mtime)) } }.toString()

    /** Убрать пометки о копиях, которых нет в папке или которые обновились (новую версию пробуем снова). */
    fun cleanSkipped(others: List<Copy>, skipped: Map<String, Skip>): MutableMap<String, Skip> {
        val byName = others.associateBy { it.name }
        return skipped.filter { (n, s) -> byName[n]?.handle == s.handle }.toMutableMap()
    }

    /** Что слить сейчас: изменившиеся с последнего слияния и не пропущенные в этой же версии; свежие — первыми. */
    fun toMerge(others: List<Copy>, seen: Map<String, String>, skipped: Map<String, Skip>): List<Copy> =
        others.filter { seen[it.name] != it.handle && skipped[it.name]?.handle != it.handle }.sortedByDescending { it.mtime }

    /** Нужен пароль другого устройства: пропущенная копия (ещё лежит в папке) новее всех слитых. */
    fun needsPassword(others: List<Copy>, seen: Map<String, String>, skipped: Map<String, Skip>): Boolean {
        val newestSkipped = others.filter { skipped[it.name]?.handle == it.handle }.maxOfOrNull { it.mtime } ?: return false
        val newestOk = others.filter { seen[it.name] == it.handle }.maxOfOrNull { it.mtime } ?: 0L
        return newestSkipped > newestOk
    }

    /** Порядок проб нового пароля: сначала пропущенные копии, потом остальные — свежие первыми. */
    fun adoptOrder(others: List<Copy>, skipped: Map<String, Skip>): List<Copy> =
        others.sortedWith(compareBy<Copy>({ skipped[it.name]?.handle != it.handle }, { -it.mtime }))
}
