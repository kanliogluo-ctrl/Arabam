package com.arac.panel

import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.*
import android.content.*
import android.graphics.*
import android.graphics.drawable.*
import android.media.AudioManager
import android.net.wifi.WifiManager
import android.text.TextUtils
import android.os.*
import android.view.*
import android.widget.*
import java.io.*
import java.net.*
import java.util.*
import kotlin.concurrent.thread

class MainActivity : Activity() {
    private lateinit var root: FrameLayout
    private val ui = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("panel", MODE_PRIVATE) }
    private var onHome = true
    private var sock: BluetoothSocket? = null
    private var server: ServerSocket? = null
    private val nav: NavView by lazy { NavView(this).apply { toastOut = { m -> ui.post { toast(m) } } } }
    private var tTitle: TextView? = null
    private var tArtist: TextView? = null
    private var tPlay: TextView? = null
    private var mTitle = ""
    private var mArtist = ""
    private var mPlaying = false
    private var obdStatus: TextView? = null
    private var obdOut: TextView? = null
    private val dir by lazy { File(Environment.getExternalStorageDirectory(), "Aktarim").apply { mkdirs() } }
    private val M = ViewGroup.LayoutParams.MATCH_PARENT
    private val W = ViewGroup.LayoutParams.WRAP_CONTENT

    // ---------- yardımcılar ----------
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun lp(w: Int, h: Int, wt: Float = 0f, m: Int = 0) =
        LinearLayout.LayoutParams(w, h, wt).apply { setMargins(dp(m), dp(m), dp(m), dp(m)) }
    private fun glass(r: Int = 28, a: Int = 0x2E) = GradientDrawable().apply {
        setColor(Color.argb(a, 255, 255, 255)); cornerRadius = dp(r).toFloat(); setStroke(dp(1), Color.argb(0x66, 255, 255, 255))
    }
    private fun pressable() = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_pressed), glass(28, 0x66)); addState(intArrayOf(), glass())
    }
    private fun txt(s: String, size: Float, bold: Boolean) = TextView(this).apply {
        text = s; textSize = size; setTextColor(Color.WHITE); gravity = Gravity.CENTER
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }
    private fun gbtn(s: String, size: Float, click: () -> Unit) = txt(s, size, true).apply {
        background = pressable(); isClickable = true; setOnClickListener { click() }
    }
    private fun show(v: View) { root.removeAllViews(); root.addView(v, FrameLayout.LayoutParams(M, M)) }
    private fun wrap(title: String, content: View): View {
        val v = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(28), dp(20), dp(28), dp(20)) }
        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        top.addView(gbtn("‹  Geri", 24f) { home() }.apply { setPadding(dp(28), 0, dp(28), 0) }, lp(W, dp(64)))
        top.addView(txt(title, 28f, true), lp(0, W, 1f))
        v.addView(top, lp(M, W, 0f, 0))
        v.addView(content, lp(M, 0, 1f, 0).apply { topMargin = dp(16) })
        return v
    }
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    // ---------- yaşam döngüsü ----------
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        root = FrameLayout(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.parseColor("#0B1030"), Color.parseColor("#2A1458"), Color.parseColor("#0E3A5C")))
        }
        setContentView(root)
        if (Build.VERSION.SDK_INT >= 23)
            requestPermissions(arrayOf("android.permission.WRITE_EXTERNAL_STORAGE", "android.permission.READ_EXTERNAL_STORAGE", "android.permission.ACCESS_FINE_LOCATION"), 1)
        registerMusic(); nav.start(); home()
    }
    override fun onNewIntent(i: Intent?) { super.onNewIntent(i); home() }
    override fun onBackPressed() { if (!onHome) home() }
    override fun onDestroy() { super.onDestroy(); nav.stop(); try { unregisterReceiver(mrcv) } catch (_: Exception) {}; try { sock?.close() } catch (_: Exception) {}; stopServer() }

    // ---------- ana ekran (sol: harita, sağ: müzik) ----------
    private fun home() {
        onHome = true
        (nav.parent as? ViewGroup)?.removeView(nav)
        nav.mini = true; nav.onTap = { navScreen() }
        val v = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(16), dp(24), dp(16)) }
        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        top.addView(txt("ARAÇ PANELİ", 20f, true).apply { gravity = Gravity.START }, lp(0, W, 1f))
        top.addView(TextClock(this).apply { format24Hour = "HH:mm"; format12Hour = "HH:mm"; textSize = 34f; setTextColor(Color.WHITE) })
        v.addView(top, lp(M, W))
        val mid = LinearLayout(this)
        val mapBox = FrameLayout(this).apply {
            background = glass(28, 0x1A)
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, o: Outline) { o.setRoundRect(0, 0, view.width, view.height, dp(28).toFloat()) }
            }
            clipToOutline = true
        }
        mapBox.addView(nav, FrameLayout.LayoutParams(M, M))
        mid.addView(mapBox, lp(0, M, 1.5f, 6))
        mid.addView(musicPanel(), lp(0, M, 1f, 6))
        v.addView(mid, lp(M, 0, 1f).apply { topMargin = dp(8) })
        val dock = LinearLayout(this)
        dock.addView(dockBtn("Müzik", "#FF5C8A", { music() }), lp(0, M, 1f, 6))
        dock.addView(dockBtn("Navigasyon", "#3DDC97", { navScreen() }, { pickApp("Navigasyon uygulamanızı seçin", "nav") }), lp(0, M, 1f, 6))
        dock.addView(dockBtn("Araç Teşhis", "#FFB84D", { obd() }), lp(0, M, 1f, 6))
        dock.addView(dockBtn("Dosya Aktarımı", "#5AA9FF", { transfer() }), lp(0, M, 1f, 6))
        v.addView(dock, lp(M, dp(84)).apply { topMargin = dp(8) })
        show(v)
        refreshMusic()
    }
    private fun dockBtn(title: String, accent: String, click: () -> Unit, long: (() -> Unit)? = null): View {
        val l = LinearLayout(this).apply {
            gravity = Gravity.CENTER; background = pressable(); isClickable = true; setOnClickListener { click() }
            if (long != null) setOnLongClickListener { long(); true }
        }
        l.addView(View(this).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.parseColor(accent)) } },
            lp(dp(14), dp(14), 0f, 0).apply { rightMargin = dp(12) })
        l.addView(txt(title, 22f, true))
        return l
    }
    private fun musicPanel(): View {
        val p = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; background = glass(28, 0x2E)
            setPadding(dp(16), dp(14), dp(16), dp(14)); isClickable = true
            setOnClickListener {
                val i = packageManager.getLaunchIntentForPackage("com.maxmpz.audioplayer")
                if (i != null) startActivity(i) else toast("Poweramp bulunamadı")
            }
        }
        val art = txt("♪", 56f, true).apply { background = GradientDrawable().apply { setColor(Color.parseColor("#55FF5C8A")); cornerRadius = dp(22).toFloat() } }
        p.addView(art, lp(dp(120), dp(120), 0f, 0))
        tTitle = txt("", 22f, true).apply { setSingleLine(); ellipsize = TextUtils.TruncateAt.END }
        tArtist = txt("", 17f, false).apply { setSingleLine(); ellipsize = TextUtils.TruncateAt.END; alpha = 0.7f }
        p.addView(tTitle, lp(M, W, 0f, 4).apply { topMargin = dp(12) })
        p.addView(tArtist, lp(M, W, 0f, 2))
        val r = LinearLayout(this)
        r.addView(gbtn("|◀", 30f) { key(KeyEvent.KEYCODE_MEDIA_PREVIOUS) }, lp(0, dp(80), 1f, 4))
        tPlay = gbtn("▶", 30f) { key(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) }
        r.addView(tPlay, lp(0, dp(80), 1.2f, 4))
        r.addView(gbtn("▶|", 30f) { key(KeyEvent.KEYCODE_MEDIA_NEXT) }, lp(0, dp(80), 1f, 4))
        p.addView(r, lp(M, W, 0f, 0).apply { topMargin = dp(10) })
        return p
    }
    private fun refreshMusic() {
        tTitle?.text = if (mTitle.isNotEmpty()) mTitle else "Müzik çalmıyor"
        tArtist?.text = if (mArtist.isNotEmpty()) mArtist else "Poweramp'ı açmak için dokunun"
        tPlay?.text = if (mPlaying) "❚❚" else "▶"
    }
    private val mrcv = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                "com.maxmpz.audioplayer.TRACK_CHANGED" -> i.getBundleExtra("track")?.let { mTitle = it.getString("title") ?: ""; mArtist = it.getString("artist") ?: "" }
                "com.maxmpz.audioplayer.STATUS_CHANGED" -> mPlaying = !i.getBooleanExtra("paused", true)
                "com.android.music.metachanged" -> { mTitle = i.getStringExtra("track") ?: mTitle; mArtist = i.getStringExtra("artist") ?: mArtist; mPlaying = i.getBooleanExtra("playing", mPlaying) }
                "com.android.music.playstatechanged" -> mPlaying = i.getBooleanExtra("playing", mPlaying)
            }
            ui.post { refreshMusic() }
        }
    }
    private fun registerMusic() {
        val f = IntentFilter()
        for (a in listOf("com.maxmpz.audioplayer.TRACK_CHANGED", "com.maxmpz.audioplayer.STATUS_CHANGED", "com.android.music.metachanged", "com.android.music.playstatechanged")) f.addAction(a)
        try { registerReceiver(mrcv, f)?.let { mrcv.onReceive(this, it) } } catch (_: Exception) {}
    }
    private fun tile(title: String, sub: String, accent: String, click: () -> Unit, long: (() -> Unit)? = null): View {
        val l = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; background = pressable()
            setPadding(dp(14), dp(14), dp(14), dp(14)); isClickable = true; setOnClickListener { click() }
            if (long != null) setOnLongClickListener { long(); true }
        }
        l.addView(View(this).apply { background = GradientDrawable().apply { setColor(Color.parseColor(accent)); cornerRadius = dp(6).toFloat() } },
            lp(dp(64), dp(8)).apply { bottomMargin = dp(20) })
        l.addView(txt(title, 30f, true))
        l.addView(txt(sub, 15f, false).apply { alpha = 0.7f })
        return l
    }

    // ---------- tam ekran offline navigasyon ----------
    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(code, perms, res)
        nav.stop(); nav.start()
    }
    private fun navScreen() {
        onHome = false
        (nav.parent as? ViewGroup)?.removeView(nav)
        nav.mini = false; nav.onTap = null
        val f = FrameLayout(this)
        f.addView(nav, FrameLayout.LayoutParams(M, M))
        f.addView(gbtn("‹  Geri", 22f) { home() }.apply { setPadding(dp(24), 0, dp(24), 0) },
            FrameLayout.LayoutParams(W, dp(60)).apply { setMargins(dp(16), dp(16), 0, 0) })
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(gbtn("Ara", 22f) { navSearch() }, lp(dp(96), dp(76), 0f, 5))
        col.addView(gbtn("Konum", 20f) { nav.recenter() }, lp(dp(96), dp(76), 0f, 5))
        col.addView(gbtn("+", 34f) { nav.zoom(1.5) }, lp(dp(96), dp(76), 0f, 5))
        col.addView(gbtn("−", 34f) { nav.zoom(1 / 1.5) }, lp(dp(96), dp(76), 0f, 5))
        col.addView(gbtn("Rota İptal", 18f) { nav.cancelRoute() }, lp(dp(96), dp(76), 0f, 5))
        f.addView(col, FrameLayout.LayoutParams(W, W, Gravity.END or Gravity.CENTER_VERTICAL).apply { rightMargin = dp(12) })
        show(f)
        if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission("android.permission.ACCESS_FINE_LOCATION") != android.content.pm.PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf("android.permission.ACCESS_FINE_LOCATION"), 2)
        nav.start()
        toast("Hedef için haritaya uzun basın veya Ara'yı kullanın")
    }
    private fun navSearch() {
        val et = EditText(this); et.hint = "Cadde / sokak adı"
        AlertDialog.Builder(this).setTitle("Hedef ara").setView(et).setNegativeButton("Vazgeç", null)
            .setPositiveButton("Ara") { _, _ ->
                val res = nav.search(et.text.toString())
                if (res.isEmpty()) toast("Bulunamadı")
                else AlertDialog.Builder(this).setTitle("Sonuçlar (yakından uzağa)")
                    .setItems(res.map { it.first }.toTypedArray()) { _, i -> nav.setDestinationEdge(res[i].second) }.show()
            }.show()
    }

    // ---------- müzik (Poweramp) ----------
    private fun key(code: Int) {
        val am = getSystemService(AUDIO_SERVICE) as AudioManager
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
    }
    private fun music() {
        onHome = false
        val c = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val r = LinearLayout(this)
        r.addView(gbtn("|◀", 56f) { key(KeyEvent.KEYCODE_MEDIA_PREVIOUS) }, lp(0, M, 1f, 8))
        r.addView(gbtn("▶ / ❚❚", 56f) { key(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) }, lp(0, M, 1.4f, 8))
        r.addView(gbtn("▶|", 56f) { key(KeyEvent.KEYCODE_MEDIA_NEXT) }, lp(0, M, 1f, 8))
        c.addView(r, lp(M, 0, 1f))
        c.addView(gbtn("Poweramp'ı Aç", 26f) {
            val i = packageManager.getLaunchIntentForPackage("com.maxmpz.audioplayer")
            if (i != null) startActivity(i) else toast("Poweramp bulunamadı")
        }, lp(M, dp(90), 0f, 8))
        show(wrap("Müzik", c))
    }

    // ---------- navigasyon (kurulu uygulamayı başlatır) ----------
    private fun openNav() {
        val li = prefs.getString("nav", null)?.let { packageManager.getLaunchIntentForPackage(it) }
        if (li != null) startActivity(li) else pickApp("Navigasyon uygulamanızı seçin", "nav")
    }
    private fun pickApp(title: String, key: String) {
        val pm = packageManager
        val apps = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .filter { it.activityInfo.packageName != packageName }
            .sortedBy { it.loadLabel(pm).toString().lowercase() }
        AlertDialog.Builder(this).setTitle(title)
            .setItems(apps.map { it.loadLabel(pm).toString() }.toTypedArray()) { _, i ->
                val p = apps[i].activityInfo.packageName
                prefs.edit().putString(key, p).apply()
                pm.getLaunchIntentForPackage(p)?.let { startActivity(it) }
            }.show()
    }

    // ---------- OBD (VGATE / ELM327 Bluetooth) ----------
    private fun obd() {
        onHome = false
        val c = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        obdStatus = txt("Bağlı değil", 22f, false)
        obdOut = TextView(this).apply { setTextColor(Color.WHITE); textSize = 26f; setPadding(dp(24), dp(16), dp(24), dp(16)); background = glass(24, 0x1A) }
        c.addView(obdStatus, lp(M, W, 0f, 6))
        c.addView(ScrollView(this).apply { addView(obdOut) }, lp(M, 0, 1f, 8))
        val r = LinearLayout(this)
        r.addView(gbtn("Cihaza Bağlan", 24f) { obdConnect() }, lp(0, M, 1f, 8))
        r.addView(gbtn("Arıza Kodlarını Oku", 24f) { readCodes() }, lp(0, M, 1f, 8))
        r.addView(gbtn("Arıza Kodlarını Sil", 24f) { clearCodes() }, lp(0, M, 1f, 8))
        c.addView(r, lp(M, dp(100)))
        show(wrap("Araç Teşhis (VGATE)", c))
    }
    private fun status(s: String) { ui.post { obdStatus?.text = s } }
    private fun say(s: String) { ui.post { obdOut?.text = s } }

    private fun obdConnect() {
        val ad = BluetoothAdapter.getDefaultAdapter()
        if (ad == null || !ad.isEnabled) { status("Bluetooth kapalı. Açıp tekrar deneyin."); return }
        val devs = ad.bondedDevices.toList()
        if (devs.isEmpty()) { status("Önce Bluetooth ayarlarından VGATE'i eşleştirin (şifre 1234 veya 0000)"); return }
        val pref = devs.firstOrNull { val n = (it.name ?: "").uppercase(); n.contains("VGATE") || n.contains("OBD") || n.contains("VLINK") || n.contains("ICAR") }
        if (pref != null) connectTo(pref) else
            AlertDialog.Builder(this).setTitle("OBD cihazını seçin")
                .setItems(devs.map { it.name ?: it.address }.toTypedArray()) { _, i -> connectTo(devs[i]) }.show()
    }
    private fun connectTo(d: BluetoothDevice) {
        status("Bağlanıyor: ${d.name}…")
        thread {
            try {
                BluetoothAdapter.getDefaultAdapter().cancelDiscovery()
                try { sock?.close() } catch (_: Exception) {}
                val s = d.createRfcommSocketToServiceRecord(UUID.fromString("00001101-0000-1000-8000-00805F9B34FB"))
                s.connect(); sock = s
                for (c in listOf("ATZ", "ATE0", "ATL0", "ATS0", "ATH0", "ATSP0")) cmd(c, 4000)
                status("Bağlandı: ${d.name}")
            } catch (e: Exception) { status("Bağlantı hatası: ${e.message}") }
        }
    }
    private fun cmd(c: String, timeout: Long = 10000): String {
        val s = sock ?: throw IOException("Önce cihaza bağlanın")
        val ins = s.inputStream
        while (ins.available() > 0) ins.read()
        s.outputStream.write((c + "\r").toByteArray()); s.outputStream.flush()
        val sb = StringBuilder(); val end = System.currentTimeMillis() + timeout
        while (System.currentTimeMillis() < end) {
            if (ins.available() > 0) { val ch = ins.read(); if (ch == '>'.code) break; sb.append(ch.toChar()) } else Thread.sleep(20)
        }
        return sb.toString().trim()
    }
    private fun parse(resp: String): List<String> {
        val out = ArrayList<String>()
        for (line in resp.split('\r', '\n')) {
            val h = line.replace(" ", "").uppercase()
            if (!h.startsWith("43") || h.length < 4) continue
            var d = h.substring(2)
            if (d.length % 4 == 2) d = d.substring(2)
            var i = 0
            while (i + 4 <= d.length) {
                val c = d.substring(i, i + 4); i += 4
                if (c == "0000") continue
                val v = c.substring(0, 1).toInt(16)
                out.add("" + "PCBU"[v shr 2] + (v and 3) + c.substring(1))
            }
        }
        return out.distinct()
    }
    private fun readCodes() {
        say("Okunuyor…")
        thread {
            try {
                val r = cmd("03"); val l = parse(r)
                say((if (l.isEmpty()) "Kayıtlı arıza kodu yok." else "Arıza kodları:\n" + l.joinToString("\n")) + "\n\n(Ham yanıt: $r)")
            } catch (e: Exception) { say("Hata: ${e.message}") }
        }
    }
    private fun clearCodes() {
        AlertDialog.Builder(this).setTitle("Arıza kodlarını sil")
            .setMessage("Tüm arıza kodları ve freeze-frame verisi silinecek. Devam edilsin mi?")
            .setNegativeButton("Vazgeç", null)
            .setPositiveButton("Sil") { _, _ ->
                thread {
                    try { val r = cmd("04"); say(if (r.contains("44")) "Arıza kodları silindi." else "Silme doğrulanamadı. Yanıt: $r") }
                    catch (e: Exception) { say("Hata: ${e.message}") }
                }
            }.show()
    }

    // ---------- Wi-Fi dosya aktarımı ----------
    private fun ip(): String {
        val i = (applicationContext.getSystemService(WIFI_SERVICE) as WifiManager).connectionInfo.ipAddress
        return if (i == 0) "Wi-Fi bağlı değil" else "%d.%d.%d.%d".format(i and 255, (i shr 8) and 255, (i shr 16) and 255, (i shr 24) and 255)
    }
    private fun transfer() {
        onHome = false
        startServer()
        val c = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
        c.addView(txt("Telefon veya bilgisayardan tarayıcıda şu adresi açın:", 22f, false))
        c.addView(txt("http://" + ip() + ":8080", 46f, true).apply { setPadding(0, dp(20), 0, dp(20)) })
        c.addView(txt("Dosyalar: " + dir.absolutePath, 18f, false).apply { alpha = 0.7f })
        c.addView(gbtn("Sunucuyu Durdur", 24f) { stopServer(); home() }.apply { setPadding(dp(40), 0, dp(40), 0) }, lp(W, dp(80), 0f, 20))
        show(wrap("Dosya Aktarımı", c))
    }
    private fun stopServer() { try { server?.close() } catch (_: Exception) {}; server = null }
    private fun startServer() {
        if (server != null) return
        thread {
            try {
                val ss = ServerSocket(8080); server = ss
                while (true) { val c = ss.accept(); thread { handle(c) } }
            } catch (_: Exception) { server = null }
        }
    }
    private fun reply(o: OutputStream, status: String, type: String, body: ByteArray) {
        o.write("HTTP/1.1 $status\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
        o.write(body); o.flush()
    }
    private fun handle(c: Socket) {
        c.use {
            try {
                val inp = BufferedInputStream(c.getInputStream()); val out = c.getOutputStream()
                fun line(): String? {
                    val sb = StringBuilder()
                    while (true) {
                        val b = inp.read()
                        if (b < 0) return if (sb.isEmpty()) null else sb.toString()
                        if (b == '\n'.code) return sb.toString().trimEnd('\r')
                        sb.append(b.toChar())
                    }
                }
                val req = line() ?: return
                val p = req.split(" ")
                val m = p[0]; val path = URLDecoder.decode(p[1], "UTF-8")
                var len = 0L
                while (true) { val h = line() ?: break; if (h.isEmpty()) break; if (h.lowercase().startsWith("content-length:")) len = h.substring(15).trim().toLong() }
                if (m == "PUT" && path.startsWith("/up?name=")) {
                    val f = File(dir, File(path.substringAfter("name=")).name)
                    f.outputStream().use { o ->
                        val buf = ByteArray(65536); var left = len
                        while (left > 0) { val n = inp.read(buf, 0, minOf(buf.size.toLong(), left).toInt()); if (n < 0) break; o.write(buf, 0, n); left -= n }
                    }
                    reply(out, "200 OK", "text/plain", "ok".toByteArray())
                } else if (m == "GET" && path.startsWith("/f/")) {
                    val f = File(dir, File(path.substring(3)).name)
                    if (f.exists()) {
                        out.write("HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nContent-Length: ${f.length()}\r\nConnection: close\r\n\r\n".toByteArray())
                        f.inputStream().use { it.copyTo(out) }; out.flush()
                    } else reply(out, "404 Not Found", "text/plain", "yok".toByteArray())
                } else {
                    val list = (dir.listFiles() ?: emptyArray()).sortedBy { it.name }.joinToString("") {
                        "<li><a style='color:#8cf' href='/f/" + URLEncoder.encode(it.name, "UTF-8").replace("+", "%20") + "'>" +
                            it.name.replace("<", "&lt;") + "</a> (" + it.length() / 1024 + " KB)</li>"
                    }
                    val html = "<!doctype html><meta charset=utf-8><meta name=viewport content='width=device-width,initial-scale=1'>" +
                        "<body style='font-family:sans-serif;background:#0f1530;color:#fff;padding:20px'>" +
                        "<h2>Araç Paneli - Dosya Aktarımı</h2><input type=file id=f multiple> <button onclick=up()>Gönder</button>" +
                        "<p id=s></p><h3>Araçtaki dosyalar</h3><ul>" + list + "</ul>" +
                        "<script>async function up(){var fs=document.getElementById('f').files;" +
                        "for(var i=0;i<fs.length;i++){document.getElementById('s').innerText='Gönderiliyor: '+fs[i].name;" +
                        "await fetch('/up?name='+encodeURIComponent(fs[i].name),{method:'PUT',body:fs[i]});}" +
                        "document.getElementById('s').innerText='Tamamlandı';location.reload();}</script>"
                    reply(out, "200 OK", "text/html; charset=utf-8", html.toByteArray())
                }
            } catch (_: Exception) {}
        }
    }
}
