package com.avitocheker

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {

    private val gray = Color.parseColor("#9A9AA0")
    private val cardBg = Color.parseColor("#1C1C1E")

    private lateinit var root: LinearLayout
    private val handler = Handler(Looper.getMainLooper())
    private var lastSig = ""

    private val refresher = object : Runnable {
        override fun run() {
            render()
            handler.postDelayed(this, 5000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK

        // один раз чистим cookies от прошлых неудачных попыток
        val sp = getSharedPreferences("avitocheker", MODE_PRIVATE)
        if (!sp.getBoolean("cookies_v2", false)) {
            android.webkit.CookieManager.getInstance().removeAllCookies(null)
            sp.edit().putBoolean("cookies_v2", true).apply()
        }

        val scroll = ScrollView(this)
        scroll.setBackgroundColor(Color.BLACK)
        root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(16), dp(28), dp(16), dp(32))
        scroll.addView(root)
        setContentView(scroll)

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    override fun onResume() {
        super.onResume()
        lastSig = ""
        handler.post(refresher)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(refresher)
    }

    // ---------- отрисовка ----------

    private fun render() {
        val searches = Store.searches(this)
        val found = Store.found(this)
        val running = Store.running(this)
        val status = Store.status(this)
        val sig = "$running|$status|" +
            searches.joinToString { "${it.id}${it.query}${it.pmin}${it.pmax}${it.place}${it.enabled}" } +
            "|${found.size}|${found.firstOrNull()?.id}"
        if (sig == lastSig) return
        lastSig = sig

        root.removeAllViews()

        root.addView(text("Avitocheker", 28f, Color.WHITE, true))
        root.addView(text(if (running) status else "Слежение не запущено", 14f, gray, false, 4))

        root.addView(button(if (running) "Остановить слежение" else "Запустить слежение", 16) {
            if (running) {
                Store.setWanted(this, false)
                WatchService.stop(this)
                Store.setRunning(this, false)
            } else if (Store.searches(this).none { it.enabled }) {
                Toast.makeText(this, "Сначала добавь и включи хотя бы один поиск", Toast.LENGTH_LONG).show()
            } else {
                Store.setWanted(this, true)
                WatchService.start(this)
            }
            lastSig = ""
            handler.postDelayed({ render() }, 600)
            handler.postDelayed({ render() }, 2500)
        })

        if (running) {
            root.addView(button("Проверить сейчас", 10) {
                WatchService.checkNow(this)
                Toast.makeText(this, "Проверяю…", Toast.LENGTH_SHORT).show()
            })
        }
        root.addView(button("Открыть Авито (пройти проверку)", 10) {
            val all = Store.searches(this)
            val first = all.firstOrNull { it.enabled } ?: all.firstOrNull()
            val u = if (first != null) Avito.buildUrl(first) else "https://www.avito.ru/"
            startActivity(Intent(this, BrowserActivity::class.java).putExtra("url", u))
        })

        // --- поиски ---
        root.addView(text("Поиски", 20f, Color.WHITE, true, 28))
        if (searches.isEmpty()) {
            root.addView(text("Пока пусто. Нажми «Добавить поиск».", 14f, gray, false, 8))
        }
        for (s in searches) {
            root.addView(searchCard(s, searches))
        }
        root.addView(button("+ Добавить поиск", 12) { editDialog(null) })

        // --- найденные ---
        root.addView(text("Найденные объявления", 20f, Color.WHITE, true, 28))
        if (found.isEmpty()) {
            root.addView(text("Пока ничего не найдено.", 14f, gray, false, 8))
        }
        val df = SimpleDateFormat("dd.MM HH:mm", Locale.getDefault())
        for (f in found.take(50)) {
            val card = card()
            card.addView(text(f.title, 16f, Color.WHITE, true))
            card.addView(text("${Fmt.price(f.price)} · ${f.search} · ${df.format(Date(f.time))}", 13f, gray, false, 2))
            card.setOnClickListener {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(f.url)))
                } catch (e: Exception) {
                    Toast.makeText(this, "Не удалось открыть ссылку", Toast.LENGTH_SHORT).show()
                }
            }
            root.addView(card)
        }
        if (found.isNotEmpty()) {
            root.addView(button("Очистить список", 12) {
                Store.clearFound(this)
                lastSig = ""
                render()
            })
        }

        // --- фон ---
        root.addView(text("Чтобы Android не усыплял приложение в фоне, разреши ему работать без ограничений батареи.", 13f, gray, false, 28))
        root.addView(button("Настройки батареи", 8) {
            try {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            } catch (e: Exception) {
                Toast.makeText(this, "Открой настройки батареи вручную", Toast.LENGTH_LONG).show()
            }
        })
    }

    private fun searchCard(s: Search, all: MutableList<Search>): View {
        val card = card()
        card.addView(text(s.query, 17f, Color.WHITE, true))
        card.addView(text(Fmt.range(s), 13f, gray, false, 2))

        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = android.view.Gravity.CENTER_VERTICAL

        val sw = Switch(this)
        sw.text = "Включён"
        sw.setTextColor(Color.WHITE)
        sw.isChecked = s.enabled
        sw.setOnCheckedChangeListener { _, checked ->
            s.enabled = checked
            Store.saveSearches(this, all)
        }
        row.addView(sw, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val del = TextView(this)
        del.text = "Удалить"
        del.setTextColor(Color.parseColor("#FF6B6B"))
        del.setPadding(dp(12), dp(8), dp(4), dp(8))
        del.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Удалить поиск?")
                .setMessage(s.query)
                .setPositiveButton("Удалить") { _, _ ->
                    all.remove(s)
                    Store.saveSearches(this, all)
                    Store.resetSeen(this, s.id)
                    lastSig = ""
                    render()
                }
                .setNegativeButton("Отмена", null)
                .show()
        }
        row.addView(del)

        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.topMargin = dp(8)
        card.addView(row, lp)

        card.setOnClickListener { editDialog(s) }
        return card
    }

    // ---------- диалог добавления / правки ----------

    private fun editDialog(existing: Search?) {
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(20), dp(8), dp(20), 0)

        fun field(hint: String, value: String, number: Boolean): EditText {
            val e = EditText(this)
            e.hint = hint
            e.setText(value)
            if (number) e.inputType = InputType.TYPE_CLASS_NUMBER
            box.addView(e)
            return e
        }

        val q = field("Что искать (например, PS4)", existing?.query ?: "", false)
        val a = field("Цена от, ₽ (можно пусто)", if ((existing?.pmin ?: 0) > 0) existing!!.pmin.toString() else "", true)
        val b = field("Цена до, ₽ (можно пусто)", if ((existing?.pmax ?: 0) > 0) existing!!.pmax.toString() else "", true)
        val place = field("Место: город, область, район (пусто = вся Россия)", existing?.place ?: "", false)

        AlertDialog.Builder(this)
            .setTitle(if (existing == null) "Новый поиск" else "Изменить поиск")
            .setView(box)
            .setPositiveButton("Сохранить") { _, _ ->
                val query = q.text.toString().trim()
                if (query.isEmpty()) {
                    Toast.makeText(this, "Напиши, что искать", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val pmin = a.text.toString().toIntOrNull() ?: 0
                val pmax = b.text.toString().toIntOrNull() ?: 0
                val where = place.text.toString().trim()
                val list = Store.searches(this)
                if (existing == null) {
                    list.add(Search(System.currentTimeMillis().toString(), query, pmin, pmax, where))
                } else {
                    val i = list.indexOfFirst { it.id == existing.id }
                    if (i >= 0) {
                        list[i] = list[i].copy(query = query, pmin = pmin, pmax = pmax, place = where)
                        Store.resetSeen(this, existing.id)
                    }
                }
                Store.saveSearches(this, list)
                lastSig = ""
                render()
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    // ---------- мелкие помощники ----------

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun text(t: String, size: Float, color: Int, bold: Boolean, topDp: Int = 0): TextView {
        val tv = TextView(this)
        tv.text = t
        tv.textSize = size
        tv.setTextColor(color)
        if (bold) tv.setTypeface(tv.typeface, android.graphics.Typeface.BOLD)
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.topMargin = dp(topDp)
        tv.layoutParams = lp
        return tv
    }

    private fun card(): LinearLayout {
        val c = LinearLayout(this)
        c.orientation = LinearLayout.VERTICAL
        c.setPadding(dp(14), dp(12), dp(14), dp(12))
        val bg = GradientDrawable()
        bg.setColor(cardBg)
        bg.cornerRadius = dp(14).toFloat()
        c.background = bg
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.topMargin = dp(10)
        c.layoutParams = lp
        return c
    }

    private fun button(label: String, topDp: Int, onClick: () -> Unit): Button {
        val b = Button(this)
        b.text = label
        b.isAllCaps = false
        b.setTextColor(Color.BLACK)
        val bg = GradientDrawable()
        bg.setColor(Color.WHITE)
        bg.cornerRadius = dp(14).toFloat()
        b.background = bg
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.topMargin = dp(topDp)
        b.layoutParams = lp
        b.setOnClickListener { onClick() }
        return b
    }
}
