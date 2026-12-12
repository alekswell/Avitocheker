package com.avitocheker

import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

object Avito {

    data class Ad(val id: String, val title: String, val price: Int, val url: String)

    sealed class Result {
        class Ok(val ads: List<Ad>) : Result()
        object Blocked : Result()
        class Error(val message: String) : Result()
    }

    private const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

    private val translit = mapOf(
        'а' to "a", 'б' to "b", 'в' to "v", 'г' to "g", 'д' to "d", 'е' to "e", 'ё' to "e",
        'ж' to "zh", 'з' to "z", 'и' to "i", 'й' to "y", 'к' to "k", 'л' to "l", 'м' to "m",
        'н' to "n", 'о' to "o", 'п' to "p", 'р' to "r", 'с' to "s", 'т' to "t", 'у' to "u",
        'ф' to "f", 'х' to "kh", 'ц' to "ts", 'ч' to "ch", 'ш' to "sh", 'щ' to "shch",
        'ы' to "y", 'э' to "e", 'ю' to "yu", 'я' to "ya", 'ь' to "", 'ъ' to ""
    )

    /** Превращает «Нижний Новгород» в «nizhniy_novgorod». Латиницу (slug с сайта) оставляет как есть. */
    fun slug(place: String): String {
        val p = place.trim().lowercase()
        if (p.isEmpty()) return "rossiya"
        if (p == "спб" || p == "питер") return "sankt-peterburg"
        val sb = StringBuilder()
        for (ch in p) {
            val t = translit[ch]
            if (t != null) {
                sb.append(t)
            } else if (ch == ' ') {
                sb.append('_')
            } else if (ch.isLetterOrDigit() || ch == '-' || ch == '_' || ch == '/') {
                sb.append(ch)
            }
        }
        return sb.toString().ifEmpty { "rossiya" }
    }

    fun buildUrl(s: Search): String {
        val q = URLEncoder.encode(s.query, "UTF-8")
        val sb = StringBuilder("https://www.avito.ru/").append(slug(s.place))
        sb.append("?q=").append(q).append("&s=104") // 104 = сначала новые
        if (s.pmin > 0) sb.append("&pmin=").append(s.pmin)
        if (s.pmax > 0) sb.append("&pmax=").append(s.pmax)
        return sb.toString()
    }

    fun fetch(s: Search): Result {
        return try {
            val conn = URL(buildUrl(s)).openConnection() as HttpURLConnection
            conn.connectTimeout = 15000
            conn.readTimeout = 20000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", UA)
            conn.setRequestProperty("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            conn.setRequestProperty("Accept-Language", "ru-RU,ru;q=0.9,en;q=0.5")
            val code = conn.responseCode
            val finalUrl = conn.url.toString().lowercase()
            if (code == 403 || code == 429 || code == 401) {
                conn.disconnect()
                return Result.Blocked
            }
            if (finalUrl.contains("captcha") || finalUrl.contains("blocked")) {
                conn.disconnect()
                return Result.Blocked
            }
            if (code !in 200..299) {
                conn.disconnect()
                return Result.Error("HTTP $code")
            }
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            conn.disconnect()
            val ads = parse(body)
            if (ads.isEmpty()) {
                val low = body.lowercase()
                if (low.contains("доступ ограничен") || low.contains("captcha") || low.contains("firewall")) {
                    return Result.Blocked
                }
            }
            Result.Ok(ads)
        } catch (e: InterruptedException) {
            throw e
        } catch (e: Exception) {
            Result.Error(e.message ?: "ошибка сети")
        }
    }

    private val itemStart = Regex("<div[^>]*data-marker=\"item\"[^>]*>")
    private val idRe = Regex("data-item-id=\"(\\d+)\"")
    private val hrefA = Regex("data-marker=\"item-title\"[^>]*href=\"([^\"]+)\"")
    private val hrefB = Regex("href=\"([^\"]+)\"[^>]*data-marker=\"item-title\"")
    private val hrefC = Regex("href=\"(/[^\"?]*_\\d{6,})")
    private val titleA = Regex("itemprop=\"name\"[^>]*>([^<]+)<")
    private val titleB = Regex("data-marker=\"item-title\"[^>]*title=\"([^\"]+)\"")
    private val priceA = Regex("itemprop=\"price\"[^>]*content=\"(\\d+)\"")
    private val priceB = Regex("content=\"(\\d+)\"[^>]*itemprop=\"price\"")
    private val tailId = Regex("_(\\d{6,})")

    fun parse(html: String): List<Ad> {
        val starts = itemStart.findAll(html).map { it.range.first }.toList()
        val out = ArrayList<Ad>()
        val used = HashSet<String>()
        for ((i, st) in starts.withIndex()) {
            val end = if (i + 1 < starts.size) starts[i + 1] else minOf(html.length, st + 20000)
            val chunk = html.substring(st, end)

            val href = hrefA.find(chunk)?.groupValues?.get(1)
                ?: hrefB.find(chunk)?.groupValues?.get(1)
                ?: hrefC.find(chunk)?.groupValues?.get(1)
                ?: continue
            val id = idRe.find(chunk)?.groupValues?.get(1)
                ?: tailId.find(href)?.groupValues?.get(1)
                ?: continue
            if (!used.add(id)) continue

            val title = decode(
                titleA.find(chunk)?.groupValues?.get(1)
                    ?: titleB.find(chunk)?.groupValues?.get(1)
                    ?: "Объявление $id"
            )
            val price = (priceA.find(chunk)?.groupValues?.get(1)
                ?: priceB.find(chunk)?.groupValues?.get(1))?.toIntOrNull() ?: 0
            val url = if (href.startsWith("http")) href else "https://www.avito.ru$href"
            out.add(Ad(id, title.trim(), price, url))
        }
        return out
    }

    private fun decode(s: String): String =
        s.replace("&quot;", "\"")
            .replace("&amp;", "&")
            .replace("&#39;", "'")
            .replace("&nbsp;", " ")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
}
