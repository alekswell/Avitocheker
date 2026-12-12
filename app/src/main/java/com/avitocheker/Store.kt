package com.avitocheker

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

data class Search(
    val id: String,
    val query: String,
    val pmin: Int,
    val pmax: Int,
    val place: String,
    var enabled: Boolean = true
)

data class Found(
    val id: String,
    val title: String,
    val price: Int,
    val url: String,
    val search: String,
    val time: Long
)

object Fmt {
    fun price(p: Int): String {
        if (p <= 0) return "цена не указана"
        return String.format(Locale.US, "%,d", p).replace(',', ' ') + " ₽"
    }

    fun range(s: Search): String {
        val from = if (s.pmin > 0) "от ${price(s.pmin)}" else ""
        val to = if (s.pmax > 0) "до ${price(s.pmax)}" else ""
        val pr = listOf(from, to).filter { it.isNotEmpty() }.joinToString(" ").ifEmpty { "любая цена" }
        val place = if (s.place.isBlank()) "вся Россия" else s.place
        return "$pr · $place"
    }
}

object Store {
    private fun p(c: Context) = c.getSharedPreferences("avitocheker", Context.MODE_PRIVATE)

    // ---- поиски ----
    @Synchronized
    fun searches(c: Context): MutableList<Search> {
        val out = ArrayList<Search>()
        val arr = JSONArray(p(c).getString("searches", "[]"))
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            out.add(
                Search(
                    o.getString("id"),
                    o.getString("query"),
                    o.optInt("pmin", 0),
                    o.optInt("pmax", 0),
                    o.optString("place", ""),
                    o.optBoolean("enabled", true)
                )
            )
        }
        return out
    }

    @Synchronized
    fun saveSearches(c: Context, list: List<Search>) {
        val arr = JSONArray()
        for (s in list) {
            arr.put(
                JSONObject()
                    .put("id", s.id)
                    .put("query", s.query)
                    .put("pmin", s.pmin)
                    .put("pmax", s.pmax)
                    .put("place", s.place)
                    .put("enabled", s.enabled)
            )
        }
        p(c).edit().putString("searches", arr.toString()).apply()
    }

    // ---- уже виденные объявления ----
    fun hasSeen(c: Context, id: String) = p(c).contains("seen_$id")

    @Synchronized
    fun seen(c: Context, id: String): LinkedHashSet<String> {
        val out = LinkedHashSet<String>()
        val arr = JSONArray(p(c).getString("seen_$id", "[]"))
        for (i in 0 until arr.length()) out.add(arr.getString(i))
        return out
    }

    @Synchronized
    fun saveSeen(c: Context, id: String, set: Set<String>) {
        val arr = JSONArray()
        for (x in set.toList().takeLast(800)) arr.put(x)
        p(c).edit().putString("seen_$id", arr.toString()).apply()
    }

    fun resetSeen(c: Context, id: String) {
        p(c).edit().remove("seen_$id").apply()
    }

    // ---- найденные ----
    @Synchronized
    fun found(c: Context): List<Found> {
        val out = ArrayList<Found>()
        val arr = JSONArray(p(c).getString("found", "[]"))
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            out.add(
                Found(
                    o.getString("id"),
                    o.getString("title"),
                    o.optInt("price", 0),
                    o.getString("url"),
                    o.optString("search", ""),
                    o.optLong("time", 0L)
                )
            )
        }
        return out
    }

    @Synchronized
    fun addFound(c: Context, f: Found) {
        val list = found(c).toMutableList()
        list.add(0, f)
        val arr = JSONArray()
        for (x in list.take(200)) {
            arr.put(
                JSONObject()
                    .put("id", x.id)
                    .put("title", x.title)
                    .put("price", x.price)
                    .put("url", x.url)
                    .put("search", x.search)
                    .put("time", x.time)
            )
        }
        p(c).edit().putString("found", arr.toString()).apply()
    }

    fun clearFound(c: Context) {
        p(c).edit().remove("found").apply()
    }

    // ---- состояние службы ----
    fun running(c: Context) = p(c).getBoolean("running", false)
    fun setRunning(c: Context, v: Boolean) = p(c).edit().putBoolean("running", v).apply()

    fun wanted(c: Context) = p(c).getBoolean("wanted", false)
    fun setWanted(c: Context, v: Boolean) = p(c).edit().putBoolean("wanted", v).apply()

    fun status(c: Context) = p(c).getString("status", "Слежение не запущено") ?: ""
    fun setStatus(c: Context, v: String) = p(c).edit().putString("status", v).apply()

    // автоподстройка частоты (секунды)
    fun interval(c: Context) = p(c).getInt("interval", 300)
    fun setInterval(c: Context, v: Int) = p(c).edit().putInt("interval", v).apply()

    fun blockStreak(c: Context) = p(c).getInt("blockStreak", 0)
    fun setBlockStreak(c: Context, v: Int) = p(c).edit().putInt("blockStreak", v).apply()
}
