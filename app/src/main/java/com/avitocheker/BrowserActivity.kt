package com.avitocheker

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient

/** Обычный браузер внутри приложения: здесь можно один раз пройти проверку Авито. */
class BrowserActivity : Activity() {

    private lateinit var wv: WebView

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.BLACK
        wv = WebView(this)
        setContentView(wv)
        val st = wv.settings
        st.javaScriptEnabled = true
        st.domStorageEnabled = true
        st.userAgentString = Avito.UA
        CookieManager.getInstance().setAcceptCookie(true)
        wv.webViewClient = WebViewClient()
        wv.loadUrl(intent.getStringExtra("url") ?: "https://www.avito.ru/")
    }

    override fun onPause() {
        super.onPause()
        CookieManager.getInstance().flush()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (wv.canGoBack()) wv.goBack() else super.onBackPressed()
    }

    override fun onDestroy() {
        wv.destroy()
        super.onDestroy()
    }
}
