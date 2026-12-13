package com.avitocheker

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.net.URLEncoder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

object Avito {

    data class Ad(val id: String, val title: String, val price: Int, val url: String)

    sealed class Result {
        class Ok(val ads: List<Ad>) : Result()
        class Blocked(val reason: String) : Result()
        class Error(val message: String) : Result()
    }

    const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

    private val translit = mapOf(
        'а' to "a", 'б' to "b", 'в' to "v", 'г' to "g", 'д' to "d", 'е' to "e", 'ё' to "e",
        'ж' to "zh", 'з' to "z", 'и' to "i", 'й' to "y", 'к' to "k", 'л' to "l", 'м' to "m",
        'н' to "n", 'о' to "o", 'п' to "p", 'р' to "r", 'с' to "s", 'т' to "t", 'у' to "u",
        'ф' to "f", 'х' to "kh", 'ц' to "ts", 'ч' to "ch", 'ш' to "sh", 'щ' to "shch",
        'ы' to "y", 'э' to "e", 'ю' to "yu", 'я' to "ya", 'ь' to "", 'ъ' to ""
    )

    /** «Нижний Новгород» -> «nizhniy_novgorod». Латиницу (slug с сайта) оставляет как есть. */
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

    /** Делает WebView похожим на обычный мобильный Chrome: без метки wv и без X-Requested-With. */
    @SuppressLint("SetJavaScriptEnabled", "RequiresFeature")
    fun configure(wv: WebView) {
        val st = wv.settings
        st.javaScriptEnabled = true
        st.domStorageEnabled = true
        st.userAgentString = st.userAgentString
            .replace("; wv", "")
            .replace(Regex(" Version/\\d+\\.\\d+"), "")
        try {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
                WebSettingsCompat.setRequestedWithHeaderOriginAllowList(st, emptySet())
            }
        } catch (e: Exception) {
        }
    }

    // Достаём объявления прямо из страницы, как их видит браузер.
    private const val JS = """
(function(){
  var out=[];
  var els=document.querySelectorAll('[data-marker="item"]');
  for(var i=0;i<els.length;i++){
    var el=els[i];
    var a=el.querySelector('[data-marker="item-title"]')||el.querySelector('a[href*="_"]');
    var p=el.querySelector('[itemprop="price"]');
    var t=el.querySelector('[itemprop="name"]')||a;
    var title='';
    if(t){title=t.getAttribute('title')||t.textContent||'';}
    out.push({
      id:el.getAttribute('data-item-id')||'',
      href:a?(a.getAttribute('href')||''):'',
      title:title,
      price:p?(p.getAttribute('content')||''):''
    });
  }
  var body='';
  try{body=document.body?document.body.innerText.slice(0,300):'';}catch(e){}
  return JSON.stringify({items:out,title:document.title||'',body:body,ready:document.readyState==='complete'});
})()
"""

    /** Блокирующий вызов: вызывать из фонового потока. */
    fun fetch(ctx: Context, s: Search): Result {
        val latch = CountDownLatch(1)
        val holder = arrayOfNulls<Result>(1)
        val main = Handler(Looper.getMainLooper())
        main.post {
            try {
                runInWebView(ctx.applicationContext, buildUrl(s), main) { r ->
                    holder[0] = r
                    latch.countDown()
                }
            } catch (e: Exception) {
                holder[0] = Result.Error(e.message ?: "ошибка браузера")
                latch.countDown()
            }
        }
        val ok = latch.await(70, TimeUnit.SECONDS)
        return holder[0] ?: Result.Error(if (ok) "нет ответа" else "таймаут")
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun runInWebView(ctx: Context, url: String, main: Handler, done: (Result) -> Unit) {
        val wv = WebView(ctx)
        configure(wv)
        val st = wv.settings
        st.blockNetworkImage = true
        st.cacheMode = WebSettings.LOAD_NO_CACHE
        CookieManager.getInstance().setAcceptCookie(true)

        var finished = false
        var httpError = 0
        val started = System.currentTimeMillis()

        fun finish(r: Result) {
            if (finished) return
            finished = true
            try {
                CookieManager.getInstance().flush()
                wv.stopLoading()
                wv.destroy()
            } catch (e: Exception) {
            }
            done(r)
        }

        wv.webViewClient = object : WebViewClient() {
            override fun onReceivedHttpError(
                view: WebView, request: WebResourceRequest, errorResponse: WebResourceResponse
            ) {
                if (request.isForMainFrame) httpError = errorResponse.statusCode
            }

            override fun onReceivedError(
                view: WebView, request: WebResourceRequest, error: WebResourceError
            ) {
                if (request.isForMainFrame) finish(Result.Error("сеть: ${error.description}"))
            }
        }

        val poll = object : Runnable {
            override fun run() {
                if (finished) return
                wv.evaluateJavascript(JS) { raw ->
                    if (finished) return@evaluateJavascript
                    val elapsed = System.currentTimeMillis() - started
                    var res: Result? = null
                    try {
                        val str = JSONTokener(raw).nextValue() as? String
                        if (str != null) {
                            val o = JSONObject(str)
                            val arr = o.getJSONArray("items")
                            if (arr.length() > 0) {
                                res = Result.Ok(parse(arr))
                            } else {
                                val title = o.optString("title")
                                val body = o.optString("body")
                                val text = (title + " " + body).lowercase()
                                val blockedPage = httpError == 403 || httpError == 429 ||
                                    text.contains("доступ ограничен") ||
                                    text.contains("captcha") || text.contains("капч") ||
                                    text.contains("проблема с ip") ||
                                    text.contains("подозрительн") ||
                                    text.contains("я не робот")
                                if (blockedPage && elapsed > 6000) {
                                    val why = if (httpError != 0) "HTTP $httpError" else title.take(40)
                                    res = Result.Blocked(why.ifBlank { "проверка" })
                                } else if (o.optBoolean("ready") && elapsed > 8000) {
                                    res = Result.Ok(emptyList())
                                }
                            }
                        }
                    } catch (e: Exception) {
                    }
                    if (res != null) {
                        finish(res)
                    } else if (elapsed > 35000) {
                        finish(
                            if (httpError != 0) Result.Blocked("HTTP $httpError")
                            else Result.Error("страница не загрузилась")
                        )
                    } else {
                        main.postDelayed(this, 1500)
                    }
                }
            }
        }

        wv.loadUrl(url)
        main.postDelayed(poll, 3000)
    }

    private val tailId = Regex("_(\\d{6,})")

    private fun parse(arr: JSONArray): List<Ad> {
        val out = ArrayList<Ad>()
        val used = HashSet<String>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val href = o.optString("href")
            if (href.isEmpty()) continue
            var id = o.optString("id")
            if (id.isEmpty()) id = tailId.find(href)?.groupValues?.get(1) ?: continue
            if (!used.add(id)) continue
            val url = if (href.startsWith("http")) href else "https://www.avito.ru$href"
            val title = o.optString("title").trim().ifEmpty { "Объявление $id" }
            val price = o.optString("price").toIntOrNull() ?: 0
            out.add(Ad(id, title, price, url))
        }
        return out
    }
}
