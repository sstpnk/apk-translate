package tech.stpnk.translate

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

internal class WebsiteTranslateClient(
    private val website: String = "https://translate.yandex.ru",
    private val api: String = "https://translate.yandex.net",
    private val nowSeconds: () -> Long = { System.nanoTime() / 1_000_000_000 }
) {
    data class Translation(val text: String, val sourceLanguage: String)

    private data class Session(val id: String, val expiresAt: Long)
    private class SessionRejected : Exception()
    private var session: Session? = null

    fun fetchLanguages(): String = requestJson(
        "$api/api/v1/tr.json/getLangs?ui=ru&srv=tr-text", operation = "Список языков недоступен"
    ).toString()

    fun parseLanguages(raw: String): List<Pair<String, String>> {
        val langs = JSONObject(raw).getJSONObject("langs")
        val result = mutableListOf<Pair<String, String>>()
        for (code in langs.keys()) {
            val name = langs.optString(code)
            if (name.isNotBlank()) result.add(code to name)
        }
        require(result.isNotEmpty())
        return result
    }

    fun translate(text: String, source: String, target: String): Translation {
        require(text.isNotBlank()) { "Введите текст для перевода" }
        require(target.isNotBlank() && target != "auto") { "Выберите язык перевода" }
        return withSession { sid ->
            val from = if (source == "auto") detect(text, target, sid) else source
            if (from == target) {
                Translation(text, from)
            } else {
                val query = form(
                    "id" to "$sid-0-0", "srv" to "tr-text", "source_lang" to from,
                    "target_lang" to target, "reason" to "paste", "format" to "text",
                    "strategy" to "0", "ajax" to "1"
                )
                val root = requestJson(
                    "$api/api/v1/tr.json/translate?$query", form("text" to text, "options" to "4"), "Ошибка перевода"
                )
                val translated = root.optJSONArray("text")?.optString(0)?.takeIf { it.isNotBlank() }
                    ?: throw IllegalStateException("Сервер не вернул перевод")
                Translation(translated, from)
            }
        }
    }

    private fun detect(text: String, target: String, sid: String): String {
        val query = form(
            "sid" to sid, "srv" to "tr-text", "text" to text,
            "hint" to "en,$target", "options" to ""
        )
        return requestJson("$api/api/v1/tr.json/detect?$query", operation = "Ошибка определения языка")
            .optString("lang").takeIf { it.isNotBlank() && it != "auto" }
            ?: throw IllegalStateException("Не удалось определить язык. Выберите его вручную.")
    }

    private fun sessionId(): String {
        session?.takeIf { nowSeconds() < it.expiresAt }?.let { return it.id }
        val root = requestJson(
            "$website/props/api/v1.0/sessions?srv=tr-text", "",
            "Не удалось получить сессию Яндекса"
        ).optJSONObject("session") ?: throw IllegalStateException("Яндекс не вернул сессию")
        val id = root.optString("id")
        val maxAge = root.optLong("maxAge")
        check(id.isNotBlank() && maxAge > 0) { "Яндекс не вернул действующую сессию" }
        session = Session(id, nowSeconds() + (maxAge - 60).coerceAtLeast(0))
        return id
    }

    private fun <T> withSession(action: (String) -> T): T {
        try {
            return action(sessionId())
        } catch (_: SessionRejected) {
            session = null
        }
        try {
            return action(sessionId())
        } catch (_: SessionRejected) {
            session = null
            throw IllegalStateException("Яндекс отклонил новую сессию. Повторите попытку позже (HTTP 403).")
        }
    }

    private fun connection(url: String, readTimeout: Int = 15000): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000
            this.readTimeout = readTimeout
            instanceFollowRedirects = false
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Origin", "https://translate.yandex.ru")
            setRequestProperty("Referer", "https://translate.yandex.ru/")
            setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 Chrome/130.0.0.0 Mobile Safari/537.36")
        }

    private fun requestJson(url: String, body: String? = null, operation: String): JSONObject {
        val connection = connection(url)
        try {
            if (body != null) {
                connection.requestMethod = "POST"
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
                OutputStreamWriter(connection.outputStream, StandardCharsets.UTF_8).use { it.write(body) }
            }
            return readJson(connection, operation)
        } finally {
            connection.disconnect()
        }
    }

    private fun readJson(connection: HttpURLConnection, operation: String): JSONObject {
        val status = connection.responseCode
        val stream = if (status in 200..299) connection.inputStream else connection.errorStream
        val raw = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
        val root = try { JSONObject(raw) } catch (_: JSONException) { null }
        val code = root?.optInt("code", 200)
        if ((status == 403 || status in 200..299) && (code == 405 || code == 406)) throw SessionRejected()
        if (status !in 200..299) throw IllegalStateException("$operation: HTTP $status")
        if (root == null) throw IllegalStateException("$operation: сервер вернул некорректный ответ")
        if (code != 200) throw IllegalStateException("$operation: код $code")
        return root
    }

    fun recognize(image: ByteArray, mime: String): Pair<String, String> = withSession { sid ->
        val boundary = "TranslatorBoundary"
        val url = "$api/ocr/v1.1/recognize?" + form(
            "srv" to "tr-image", "lang" to "*", "rotate" to "auto", "sid" to sid
        )
        val connection = connection(url, 45000)
        connection.requestMethod = "POST"
        connection.doOutput = true
        connection.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
        val safeMime = if (mime.matches(Regex("image/[a-zA-Z0-9.+-]+"))) mime else "image/jpeg"
        try {
            connection.outputStream.use { out ->
                out.write(("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"blob\"\r\nContent-Type: $safeMime\r\n\r\n").toByteArray(StandardCharsets.UTF_8))
                out.write(image)
                out.write("\r\n--$boundary--\r\n".toByteArray(StandardCharsets.UTF_8))
            }
            val root = readJson(connection, "Ошибка распознавания")
            check(root.optString("status") == "success") { "Не удалось распознать изображение" }
            val data = root.getJSONObject("data")
            val blocks = data.optJSONArray("blocks") ?: JSONArray()
            val lines = mutableListOf<String>()
            for (i in 0 until blocks.length()) {
                val boxes = blocks.optJSONObject(i)?.optJSONArray("boxes") ?: continue
                for (j in 0 until boxes.length()) {
                    val text = boxes.optJSONObject(j)?.optString("text").orEmpty().trim()
                    if (text.isNotEmpty()) lines.add(text)
                }
            }
            check(lines.isNotEmpty()) { "На изображении не найден текст" }
            Pair(lines.joinToString("\n"), data.optString("detected_lang"))
        } finally {
            connection.disconnect()
        }
    }

    private fun form(vararg fields: Pair<String, String>): String = fields.joinToString("&") {
        URLEncoder.encode(it.first, "UTF-8") + "=" + URLEncoder.encode(it.second, "UTF-8")
    }
}
