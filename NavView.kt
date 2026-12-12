package com.arac.panel

import android.content.Context
import android.graphics.*
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Bundle
import android.os.Environment
import android.os.Looper
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.util.*
import kotlin.concurrent.thread
import kotlin.math.*

/** Offline harita + hız + hız sınırı + rota. Veri: /sdcard/Aktarim/yol.bin (harita_hazirla.py üretir). */
class NavView(c: Context) : View(c) {
    var toastOut: (String) -> Unit = {}
    var mini = false
    var onTap: (() -> Unit)? = null

    // ---- veri ----
    @Volatile private var loaded = false
    private var msg = "Harita yükleniyor…"
    private var nn = 0; private var ne = 0
    private var nlat = IntArray(0); private var nlon = IntArray(0)
    private var ea = IntArray(0); private var eb = IntArray(0); private var en = IntArray(0)
    private var spd = ByteArray(0); private var fl = ByteArray(0)
    private val names = ArrayList<String>()
    private val CELL = 10000
    private var minLat = 0; private var minLon = 0; private var gw = 1; private var gh = 1
    private var gStart = IntArray(0); private var gEdges = IntArray(0)
    private var aStart = IntArray(0); private var aEdge = IntArray(0)
    private var cosC = 0.8

    // ---- durum ----
    private var hasFix = false
    private var curLat = 0.0; private var curLon = 0.0
    private var brg = 0f; private var kmh = 0f
    private var curEdge = -1; private var limit = 0; private var limitEst = false; private var roadName = ""
    private var cLat = 0.0; private var cLon = 0.0; private var mpp = 5.0
    private var following = true; private var lastTouch = 0L; private var lastBeep = 0L
    private var lastOx = 0f; private var lastOy = 0f; private var lastRot = 0f; private var lastMLon = 1.0
    private var started = false
    private var tts: TextToSpeech? = null; private var ttsOk = false
    private val lm = c.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    private val tone by lazy { ToneGenerator(AudioManager.STREAM_NOTIFICATION, 80) }

    // ---- rota ----
    private var routing = false
    private var destNode = -1
    private var routeNodes = IntArray(0); private var routeEdges = IntArray(0)
    private var cum = FloatArray(0); private var cumT = FloatArray(0)
    private var rIdx = 0; private var off = 0; private var spokenKey = -1
    private var manText = ""; private var manDist = 0.0; private var nextName = ""
    private var remDist = 0.0; private var remMin = 0

    // ---- çizim ----
    private val dm = resources.displayMetrics.density
    private val roadP = Array(7) { Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND } }
    private val roadCol = intArrayOf(0xFFFF9F43.toInt(), 0xFFFFD166.toInt(), 0xFFFFFFFF.toInt(), 0xCCFFFFFF.toInt(), 0x99FFFFFF.toInt(), 0x66FFFFFF.toInt(), 0x44FFFFFF.toInt())
    private val roadW = floatArrayOf(16f, 14f, 11f, 9f, 7f, 6f, 4f)
    private val paths = Array(7) { Path() }
    private val rp = Path()
    private val routeP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; color = 0xFF3DA5FF.toInt() }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strk = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD }
    private val arrow = Path().apply { moveTo(0f, -22 * dm); lineTo(15 * dm, 18 * dm); lineTo(0f, 9 * dm); lineTo(-15 * dm, 18 * dm); close() }

    init {
        setBackgroundColor(Color.TRANSPARENT)
        thread { load() }
    }

    // ================= YÜKLEME =================
    private fun load() {
        val f = File(Environment.getExternalStorageDirectory(), "Aktarim/yol.bin")
        if (!f.exists()) { msg = "yol.bin bulunamadı.\nHız göstergesi çalışır; harita için yol.bin dosyasını\nDosya Aktarımı ile yükleyin."; postInvalidate(); return }
        try {
            RandomAccessFile(f, "r").use { raf ->
                val bb = raf.channel.map(FileChannel.MapMode.READ_ONLY, 0, raf.length()).order(ByteOrder.LITTLE_ENDIAN)
                val mg = ByteArray(4); bb.get(mg)
                if (String(mg) != "YOL1") throw Exception("Geçersiz dosya")
                nn = bb.int; ne = bb.int; val nNames = bb.int
                fun ints(n: Int): IntArray { val a = IntArray(n); bb.asIntBuffer().get(a); bb.position(bb.position() + n * 4); return a }
                nlat = ints(nn); nlon = ints(nn); ea = ints(ne); eb = ints(ne); en = ints(ne)
                spd = ByteArray(ne); bb.get(spd); fl = ByteArray(ne); bb.get(fl)
                repeat(nNames) { val l = bb.short.toInt() and 0xFFFF; val b = ByteArray(l); bb.get(b); names.add(String(b, Charsets.UTF_8)) }
            }
            buildIndex()
            msg = ""; loaded = true
        } catch (e: Throwable) { msg = "Harita yüklenemedi: ${e.message}"; loaded = false }
        postInvalidate()
    }
    private fun buildIndex() {
        var a = Int.MAX_VALUE; var b = Int.MIN_VALUE; var c = Int.MAX_VALUE; var d = Int.MIN_VALUE
        for (i in 0 until nn) { val la = nlat[i]; val lo = nlon[i]; if (la < a) a = la; if (la > b) b = la; if (lo < c) c = lo; if (lo > d) d = lo }
        minLat = a; minLon = c; gw = (d - c) / CELL + 1; gh = (b - a) / CELL + 1
        if (gw.toLong() * gh > 40_000_000L) throw Exception("Bölge çok büyük, daha küçük bölge üretin")
        cosC = cos(Math.toRadians((a + b) / 2.0 * 1e-6))
        val cnt = IntArray(gw * gh + 1)
        for (e in 0 until ne) cnt[cellOf((nlat[ea[e]] + nlat[eb[e]]) / 2, (nlon[ea[e]] + nlon[eb[e]]) / 2) + 1]++
        for (i in 1 until cnt.size) cnt[i] += cnt[i - 1]
        gStart = cnt; gEdges = IntArray(ne)
        val pos = cnt.copyOf()
        for (e in 0 until ne) { val cl = cellOf((nlat[ea[e]] + nlat[eb[e]]) / 2, (nlon[ea[e]] + nlon[eb[e]]) / 2); gEdges[pos[cl]++] = e }
        val deg = IntArray(nn + 1)
        for (e in 0 until ne) { deg[ea[e] + 1]++; if ((fl[e].toInt() and 1) == 0) deg[eb[e] + 1]++ }
        for (i in 1..nn) deg[i] += deg[i - 1]
        aStart = deg; aEdge = IntArray(deg[nn])
        val ap = deg.copyOf()
        for (e in 0 until ne) { aEdge[ap[ea[e]]++] = e; if ((fl[e].toInt() and 1) == 0) aEdge[ap[eb[e]]++] = e }
        if (!hasFix) { cLat = (a + b) / 2.0 * 1e-6; cLon = (c + d) / 2.0 * 1e-6 }
    }
    private fun cellOf(la: Int, lo: Int): Int {
        val r = ((la - minLat) / CELL).coerceIn(0, gh - 1); val c = ((lo - minLon) / CELL).coerceIn(0, gw - 1)
        return r * gw + c
    }
    private inline fun forEdgesNear(la: Double, lo: Double, radM: Double, fn: (Int) -> Unit) {
        val dLat = radM / 111320.0; val dLon = radM / (111320.0 * cos(Math.toRadians(la)))
        val r0 = max(0, floor(((la - dLat) * 1e6 - minLat) / CELL).toInt() - 1)
        val r1 = min(gh - 1, floor(((la + dLat) * 1e6 - minLat) / CELL).toInt() + 1)
        val c0 = max(0, floor(((lo - dLon) * 1e6 - minLon) / CELL).toInt() - 1)
        val c1 = min(gw - 1, floor(((lo + dLon) * 1e6 - minLon) / CELL).toInt() + 1)
        for (r in r0..r1) for (c in c0..c1) { val cell = r * gw + c; for (i in gStart[cell] until gStart[cell + 1]) fn(gEdges[i]) }
    }

    // ================= YARDIMCILAR =================
    private fun angDiff(x: Double): Double { var d = x % 360.0; if (d > 180) d -= 360; if (d <= -180) d += 360; return d }
    private fun distM(la1: Double, lo1: Double, la2: Double, lo2: Double): Double {
        val dy = (la1 - la2) * 111320.0; val dx = (lo1 - lo2) * 111320.0 * cos(Math.toRadians((la1 + la2) / 2)); return hypot(dx, dy)
    }
    private fun edgeLen(e: Int): Float {
        val dy = (nlat[ea[e]] - nlat[eb[e]]) * 0.11132; val dx = (nlon[ea[e]] - nlon[eb[e]]) * 0.11132 * cosC
        return sqrt(dx * dx + dy * dy).toFloat()
    }
    private fun cost(e: Int): Float { val sp = min(max(spd[e].toInt() and 0xFF, 20), 120); return edgeLen(e) / (sp / 3.6f * 0.9f) }
    private fun brgNodes(a: Int, b: Int): Double {
        val dx = (nlon[b] - nlon[a]) * cosC; val dy = (nlat[b] - nlat[a]).toDouble()
        return (Math.toDegrees(atan2(dx, dy)) + 360) % 360
    }
    private fun fmtDist(m: Double) = if (m < 1000) "${(m / 10).roundToInt() * 10} m" else "%.1f km".format(m / 1000)
    private fun speak(s: String) { if (ttsOk) try { tts?.speak(s, TextToSpeech.QUEUE_FLUSH, null) } catch (_: Exception) {} }

    // ================= KONUM =================
    private val ll = object : LocationListener {
        override fun onLocationChanged(l: Location) { onFix(l) }
        override fun onStatusChanged(p: String?, s: Int, e: Bundle?) {}
        override fun onProviderEnabled(p: String) {}
        override fun onProviderDisabled(p: String) {}
    }
    fun start() {
        if (started) return
        started = true
        try { lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, ll, Looper.getMainLooper()) }
        catch (e: SecurityException) { toastOut("Konum izni verilmedi") } catch (e: Exception) { toastOut("GPS açılamadı") }
        tts = TextToSpeech(context) { st ->
            if (st == TextToSpeech.SUCCESS) { try { tts?.language = Locale("tr", "TR"); ttsOk = true } catch (_: Exception) {} }
        }
    }
    fun stop() {
        started = false
        try { lm.removeUpdates(ll) } catch (_: Exception) {}
        try { tts?.shutdown() } catch (_: Exception) {}
        tts = null; ttsOk = false
    }
    private fun onFix(l: Location) {
        curLat = l.latitude; curLon = l.longitude; hasFix = true
        kmh = if (l.hasSpeed()) l.speed * 3.6f else 0f
        if (kmh > 3f && l.hasBearing()) brg = l.bearing
        if (kmh < 1.5f) kmh = 0f
        val e = match(curLat, curLon)
        curEdge = e
        if (e >= 0) { limit = spd[e].toInt() and 0xFF; limitEst = (fl[e].toInt() and 2) == 0; roadName = if (en[e] >= 0) names[en[e]] else "" }
        else { limit = 0; roadName = "" }
        val now = SystemClock.uptimeMillis()
        if (limit > 0 && !limitEst && kmh >= limit + 1 && now - lastBeep > 15000) {
            lastBeep = now; try { tone.startTone(ToneGenerator.TONE_PROP_BEEP, 200) } catch (_: Exception) {}
        }
        if (!following && now - lastTouch > 12000) following = true
        if (routeNodes.size > 1) updateGuidance()
        invalidate()
    }
    private fun match(la: Double, lo: Double): Int {
        if (!loaded) return -1
        val mLon = 111320.0 * cos(Math.toRadians(la)); var best = -1; var bs = 1e9
        val moving = kmh > 5f
        forEdgesNear(la, lo, 60.0) { e ->
            val ax = (nlon[ea[e]] * 1e-6 - lo) * mLon; val ay = (nlat[ea[e]] * 1e-6 - la) * 111320.0
            val bx = (nlon[eb[e]] * 1e-6 - lo) * mLon; val by = (nlat[eb[e]] * 1e-6 - la) * 111320.0
            val dx = bx - ax; val dy = by - ay; val l2 = dx * dx + dy * dy
            var t = if (l2 > 0) (-ax * dx - ay * dy) / l2 else 0.0
            t = t.coerceIn(0.0, 1.0)
            val d = hypot(ax + t * dx, ay + t * dy)
            if (d <= 50.0) {
                var sc = d
                if (moving) {
                    val sb = Math.toDegrees(atan2(dx, dy)); var diff = abs(angDiff(brg.toDouble() - sb))
                    if ((fl[e].toInt() and 1) == 0) diff = min(diff, 180 - diff)
                    sc += diff * 0.35
                }
                if (e == curEdge) sc -= 6
                if (sc < bs) { bs = sc; best = e }
            }
        }
        return best
    }

    // ================= ROTA =================
    private fun nearestNode(la: Double, lo: Double): Int {
        if (!loaded) return -1
        for (rad in doubleArrayOf(200.0, 1000.0, 5000.0)) {
            var best = -1; var bd = Double.MAX_VALUE
            forEdgesNear(la, lo, rad) { e ->
                for (n in intArrayOf(ea[e], eb[e])) {
                    val d = distM(la, lo, nlat[n] * 1e-6, nlon[n] * 1e-6)
                    if (d < bd) { bd = d; best = n }
                }
            }
            if (best >= 0) return best
        }
        return -1
    }
    fun setDestinationPoint(la: Double, lo: Double) {
        if (!loaded) { toastOut("Harita yüklü değil"); return }
        val n = nearestNode(la, lo)
        if (n < 0) toastOut("Yakında yol bulunamadı") else routeTo(n)
    }
    fun setDestinationEdge(e: Int) { if (loaded) routeTo(ea[e]) }
    private fun routeTo(t: Int) {
        if (!hasFix) { toastOut("GPS konumu bekleniyor"); return }
        val s = nearestNode(curLat, curLon)
        if (s < 0) { toastOut("Konumunuz yol ağına uzak"); return }
        destNode = t; routing = true; invalidate()
        thread {
            val r = astar(s, t)
            post {
                routing = false
                if (r == null) toastOut("Rota bulunamadı") else applyRoute(s, r)
                invalidate()
            }
        }
    }
    private fun key(f: Float, n: Int) = (java.lang.Float.floatToIntBits(f).toLong() shl 32) or n.toLong()
    private fun astar(s: Int, t: Int): IntArray? {
        val g = FloatArray(nn) { Float.MAX_VALUE }; val pe = IntArray(nn) { -1 }
        val tla = nlat[t]; val tlo = nlon[t]
        fun h(n: Int): Float { val dy = (nlat[n] - tla) * 0.11132; val dx = (nlon[n] - tlo) * 0.11132 * cosC; return (sqrt(dx * dx + dy * dy) / 33.3).toFloat() }
        val pq = PriorityQueue<Long>()
        g[s] = 0f; pq.add(key(h(s), s))
        var found = false
        while (pq.isNotEmpty()) {
            val k = pq.poll()!!; val u = (k and 0xFFFFFFFFL).toInt(); val f = java.lang.Float.intBitsToFloat((k shr 32).toInt())
            if (u == t) { found = true; break }
            if (f > g[u] + h(u) + 0.01f) continue
            for (i in aStart[u] until aStart[u + 1]) {
                val e = aEdge[i]; val v = if (ea[e] == u) eb[e] else ea[e]
                val ng = g[u] + cost(e)
                if (ng < g[v]) { g[v] = ng; pe[v] = e; pq.add(key(ng + h(v), v)) }
            }
        }
        if (!found) return null
        val out = ArrayList<Int>(); var n = t
        while (n != s) { val e = pe[n]; out.add(e); n = if (eb[e] == n) ea[e] else eb[e] }
        out.reverse(); return out.toIntArray()
    }
    private fun applyRoute(s: Int, edges: IntArray) {
        val nodes = IntArray(edges.size + 1); nodes[0] = s
        val cd = FloatArray(nodes.size); val ct = FloatArray(nodes.size); var u = s
        for (i in edges.indices) { val e = edges[i]; val v = if (ea[e] == u) eb[e] else ea[e]; nodes[i + 1] = v; cd[i + 1] = cd[i] + edgeLen(e); ct[i + 1] = ct[i] + cost(e); u = v }
        routeNodes = nodes; routeEdges = edges; cum = cd; cumT = ct; rIdx = 0; off = 0; spokenKey = -1
        updateGuidance(); toastOut("Rota hazır: ${fmtDist(cd[cd.size - 1].toDouble())}")
    }
    fun cancelRoute() { routeNodes = IntArray(0); routeEdges = IntArray(0); destNode = -1; invalidate() }
    private fun updateGuidance() {
        val rn = routeNodes; if (rn.size < 2) return
        var best = rIdx; var bd = 1e9
        for (i in max(0, rIdx - 3)..min(rn.size - 1, rIdx + 80)) {
            val d = distM(curLat, curLon, nlat[rn[i]] * 1e-6, nlon[rn[i]] * 1e-6); if (d < bd) { bd = d; best = i }
        }
        rIdx = best
        if (bd > 70) { off++; if (off >= 3 && !routing) { off = 0; toastOut("Yeniden hesaplanıyor"); routeTo(destNode); return } } else off = 0
        remDist = (cum[cum.size - 1] - cum[rIdx]).toDouble()
        remMin = ((cumT[cumT.size - 1] - cumT[rIdx]) / 60f).roundToInt()
        if (remDist < 30) { toastOut("Hedefe ulaştınız"); speak("Hedefe ulaştınız"); cancelRoute(); return }
        manText = "Düz devam"; manDist = remDist; nextName = ""
        var i = rIdx
        while (i < rn.size - 2 && cum[i] - cum[rIdx] < 3000) {
            val d = angDiff(brgNodes(rn[i + 1], rn[i + 2]) - brgNodes(rn[i], rn[i + 1]))
            val nameChange = en[routeEdges[i]] != en[routeEdges[i + 1]]
            if (abs(d) >= 35 && (nameChange || abs(d) >= 60)) {
                manDist = (cum[i + 1] - cum[rIdx]).toDouble()
                manText = when { abs(d) > 150 -> "U dönüşü"; d >= 60 -> "Sağa dön"; d >= 35 -> "Hafif sağa"; d <= -60 -> "Sola dön"; else -> "Hafif sola" }
                val nm = en[routeEdges[i + 1]]; nextName = if (nm >= 0) names[nm] else ""
                break
            }
            i++
        }
        if (manText != "Düz devam" && manDist < 350 && spokenKey != i) { spokenKey = i; speak("${(manDist / 10).roundToInt() * 10} metre sonra ${manText.lowercase(Locale("tr", "TR"))}") }
    }

    // ================= ARAMA =================
    fun search(q: String): List<Pair<String, Int>> {
        if (!loaded || q.isBlank()) return emptyList()
        val tr = Locale("tr", "TR"); val needle = q.trim().lowercase(tr)
        val ok = BooleanArray(names.size) { names[it].lowercase(tr).contains(needle) }
        val bestE = IntArray(names.size) { -1 }; val bestD = DoubleArray(names.size) { 1e18 }
        val la = if (hasFix) curLat else cLat; val lo = if (hasFix) curLon else cLon
        for (e in 0 until ne) {
            val n = en[e]; if (n < 0 || !ok[n]) continue
            val d = distM(la, lo, (nlat[ea[e]] + nlat[eb[e]]) * 0.5e-6, (nlon[ea[e]] + nlon[eb[e]]) * 0.5e-6)
            if (d < bestD[n]) { bestD[n] = d; bestE[n] = e }
        }
        return names.indices.filter { bestE[it] >= 0 }.sortedBy { bestD[it] }.take(30).map { "${names[it]} — ${fmtDist(bestD[it])}" to bestE[it] }
    }

    // ================= DOKUNMA =================
    fun recenter() { following = true; invalidate() }
    fun zoom(f: Double) { mpp = (mpp / f).coerceIn(1.0, 120.0); invalidate() }
    private val gd = GestureDetector(c, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean = true
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            following = false
            cLon += dx * mpp / lastMLon; cLat -= dy * mpp / 111320.0; invalidate(); return true
        }
        override fun onLongPress(e: MotionEvent) {
            val x = e.x - lastOx; val y = e.y - lastOy; val t = Math.toRadians(lastRot.toDouble())
            val u = x * cos(t) + y * sin(t); val v = -x * sin(t) + y * cos(t)
            setDestinationPoint(cLat - v * mpp / 111320.0, cLon + u * mpp / lastMLon)
        }
    })
    private val sg = ScaleGestureDetector(c, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean { zoom(d.scaleFactor.toDouble()); return true }
    })
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (mini) { if (e.actionMasked == MotionEvent.ACTION_UP) onTap?.invoke(); return true }
        lastTouch = SystemClock.uptimeMillis(); sg.onTouchEvent(e); if (!sg.isInProgress) gd.onTouchEvent(e); return true
    }

    // ================= ÇİZİM =================
    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val savedMpp = mpp
        if (mini) mpp = 7.0
        val follow = hasFix && (following || mini)
        if (follow) { cLat = curLat; cLon = curLon }
        val ox = w / 2; val oy = if (follow) h * 0.66f else h / 2
        val rot = if (follow) -brg else 0f
        val mLon = 111320.0 * cos(Math.toRadians(cLat))
        lastOx = ox; lastOy = oy; lastRot = rot; lastMLon = mLon
        val kLat = 111320.0 / mpp; val kLon = mLon / mpp
        c.save(); c.translate(ox, oy); c.rotate(rot)
        if (loaded) {
            val R = hypot(w, h).toDouble()
            val maxCls = when { mpp > 40 -> 2; mpp > 12 -> 4; mpp > 5 -> 5; else -> 6 }
            for (p in paths) p.rewind()
            forEdgesNear(cLat, cLon, R * mpp) { e ->
                val cl = (fl[e].toInt() shr 2) and 7
                if (cl <= maxCls) {
                    val a = ea[e]; val b = eb[e]
                    val x1 = ((nlon[a] * 1e-6 - cLon) * kLon).toFloat(); val y1 = (-(nlat[a] * 1e-6 - cLat) * kLat).toFloat()
                    val x2 = ((nlon[b] * 1e-6 - cLon) * kLon).toFloat(); val y2 = (-(nlat[b] * 1e-6 - cLat) * kLat).toFloat()
                    if (!((x1 > R && x2 > R) || (x1 < -R && x2 < -R) || (y1 > R && y2 > R) || (y1 < -R && y2 < -R))) {
                        paths[cl].moveTo(x1, y1); paths[cl].lineTo(x2, y2)
                    }
                }
            }
            for (cl in 6 downTo 0) {
                val p = roadP[cl]; p.color = roadCol[cl]; p.strokeWidth = max(1.6f * dm, (roadW[cl] / mpp).toFloat())
                c.drawPath(paths[cl], p)
            }
            if (routeNodes.size > 1) {
                rp.rewind()
                for (i in routeNodes.indices) {
                    val n = routeNodes[i]; val x = ((nlon[n] * 1e-6 - cLon) * kLon).toFloat(); val y = (-(nlat[n] * 1e-6 - cLat) * kLat).toFloat()
                    if (i == 0) rp.moveTo(x, y) else rp.lineTo(x, y)
                }
                routeP.strokeWidth = max(7f * dm, (14 / mpp).toFloat()); c.drawPath(rp, routeP)
                val d = routeNodes[routeNodes.size - 1]
                fill.color = 0xFFE53935.toInt(); c.drawCircle(((nlon[d] * 1e-6 - cLon) * kLon).toFloat(), (-(nlat[d] * 1e-6 - cLat) * kLat).toFloat(), 10 * dm, fill)
            }
        }
        if (hasFix) {
            c.save()
            c.translate(((curLon - cLon) * kLon).toFloat(), (-(curLat - cLat) * kLat).toFloat()); c.rotate(brg)
            fill.color = 0xFF3DA5FF.toInt(); c.drawPath(arrow, fill)
            strk.color = Color.WHITE; strk.strokeWidth = 2 * dm; c.drawPath(arrow, strk)
            c.restore()
        }
        c.restore()
        if (mini) { val sc = 0.62f; c.save(); c.scale(sc, sc); drawOverlay(c, w / sc, h / sc); c.restore() }
        else drawOverlay(c, w, h)
        mpp = savedMpp
    }
    private fun card(c: Canvas, l: Float, t: Float, r: Float, b: Float) {
        fill.color = 0xB3101830.toInt(); c.drawRoundRect(l, t, r, b, 24 * dm, 24 * dm, fill)
        strk.color = 0x66FFFFFF.toInt(); strk.strokeWidth = dm; c.drawRoundRect(l, t, r, b, 24 * dm, 24 * dm, strk)
    }
    private fun fit(s: String, maxW: Float): String { val n = tp.breakText(s, true, maxW, null); return if (n < s.length) s.substring(0, max(0, n - 1)) + "…" else s }
    private fun drawOverlay(c: Canvas, w: Float, h: Float) {
        val pad = 20 * dm
        if (msg.isNotEmpty()) {
            tp.color = 0xCCFFFFFF.toInt(); tp.textSize = 22 * dm; tp.textAlign = Paint.Align.CENTER
            var y = h / 2 - 30 * dm; for (ln in msg.split("\n")) { c.drawText(ln, w / 2, y, tp); y += 32 * dm }
        }
        // hız kartı
        val cw = 230 * dm; val ch = 130 * dm; val cl = pad; val ct = h - pad - ch
        card(c, cl, ct, cl + cw, ct + ch)
        val over = limit > 0 && kmh >= limit + 1
        tp.textAlign = Paint.Align.CENTER; tp.color = if (over) 0xFFFF5A5A.toInt() else Color.WHITE; tp.textSize = 84 * dm
        c.drawText(kmh.roundToInt().toString(), cl + cw / 2, ct + ch * 0.68f, tp)
        tp.textSize = 20 * dm; tp.color = 0xB3FFFFFF.toInt(); c.drawText("km/sa", cl + cw / 2, ct + ch * 0.92f, tp)
        // hız sınırı tabelası
        val r = 55 * dm; val sx = cl + cw + 20 * dm + r; val sy = ct + ch / 2
        if (limit > 0) {
            fill.color = Color.WHITE; c.drawCircle(sx, sy, r, fill)
            strk.color = 0xFFE53935.toInt(); strk.strokeWidth = 10 * dm; c.drawCircle(sx, sy, r - 5 * dm, strk)
            tp.color = Color.BLACK; tp.textSize = (if (limit >= 100) 38 else 46) * dm
            c.drawText((if (limitEst) "~" else "") + limit, sx, sy + 15 * dm, tp)
        }
        // yol adı
        if (roadName.isNotEmpty()) {
            tp.textSize = 26 * dm; tp.color = Color.WHITE; val t = fit(roadName, w * 0.5f)
            val tw = tp.measureText(t) + 48 * dm
            card(c, w / 2 - tw / 2, pad, w / 2 + tw / 2, pad + 56 * dm); c.drawText(t, w / 2, pad + 38 * dm, tp)
        }
        if (routing) { tp.textSize = 22 * dm; tp.color = Color.WHITE; c.drawText("Rota hesaplanıyor…", w / 2, pad + 100 * dm, tp) }
        // yönlendirme kartı
        val left = sx + r + 20 * dm; val right = w - 120 * dm
        if (routeNodes.size > 1 && right - left > 200 * dm) {
            card(c, left, ct, right, ct + ch)
            tp.textAlign = Paint.Align.LEFT; val mw = right - left - 40 * dm
            tp.color = Color.WHITE; tp.textSize = 30 * dm; c.drawText(fit("$manText  ${fmtDist(manDist)}", mw), left + 20 * dm, ct + 42 * dm, tp)
            tp.color = 0xCCFFFFFF.toInt(); tp.textSize = 22 * dm; c.drawText(fit(nextName, mw), left + 20 * dm, ct + 76 * dm, tp)
            val mm = if (remMin >= 60) "${remMin / 60} sa ${remMin % 60} dk" else "$remMin dk"
            tp.color = 0xFF3DDC97.toInt(); tp.textSize = 24 * dm; c.drawText("${fmtDist(remDist)}  •  $mm", left + 20 * dm, ct + 112 * dm, tp)
            tp.textAlign = Paint.Align.CENTER
        }
    }
}
