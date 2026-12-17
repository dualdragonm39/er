package com.gaplearrow.app

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.StateListDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlin.math.abs

class OverlayService : Service() {
    companion object {
        const val ACTION_START_CAPTURE = "com.gaplearrow.START_CAPTURE"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        private const val INTERVAL_FAST_MS = 500L
        private const val INTERVAL_NORMAL_MS = 900L
        private const val VISION_MAX_AGE_MS = 2500L
        private const val COUNTS_MAX_AGE_MS = 5000L
        private const val MIN_CONF = 0.65f
    }

    /** Hasil analisis CV satu frame (dihitung di thread latar, dipakai di thread utama). */
    private class FrameAnalysis(val vision: VisionResult?, val mode: String, val failed: Boolean)

    /** Saran yang ditampilkan di panel dan di layar game. */
    private class Advice(
        val text: String,
        val bestCard: Int? = null,
        val bestEnd: Int? = null,
        val label: String = "",
        /** Teks besar untuk ditampilkan di tengah layar game; null = tidak ada saran. */
        val banner: String? = null
    )

    private lateinit var wm: WindowManager
    private var panel: View? = null
    private var panelParams: WindowManager.LayoutParams? = null
    private var arrow: ArrowView? = null
    private var projection: MediaProjection? = null
    private var projCallback: MediaProjection.Callback? = null
    private var reader: ImageReader? = null
    private var display: VirtualDisplay? = null
    private var capW = 0
    private var capH = 0
    private var frameThread: HandlerThread? = null
    private var frameHandler: Handler? = null
    private val recognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
    private var statusView: TextView? = null
    private val channel = "gaplearrow_v05"
    private val dominoVision = DominoVision()
    private val autoHandLayout = AutoHandLayout()
    private val roiStore by lazy { RoiCalibrationStore(this) }
    private val settings by lazy { getSharedPreferences("gaplearrow_settings", Context.MODE_PRIVATE) }
    private var latestVision = VisionResult()
    private var latestVisionAt = 0L
    private var lastFrameAt = 0L // hanya dipakai thread latar
    @Volatile private var frameIntervalMs = INTERVAL_FAST_MS
    private val passDetection = PassDetection()
    private val modelStore by lazy { ModelStore(this) }
    private var engine: RlPolicyEngine? = null
    private var engineStamp = ""
    private var hidden: FloatArray? = null
    private var hiddenVersion = 0
    private var evalKey = ""
    private var evalResult: RlResult? = null
    private var evalHandKey = ""
    private var cvStatus = ""
    private var ocrStatus = ""
    private var shuttingDown = false
    private var arrowFromAi = false
    private var screenTip = true
    private var minimized = false
    private var remaining: IntArray? = null
    private var remainingAt = 0L
    private val round = RoundTracker()
    private val uiHandler by lazy { Handler(Looper.getMainLooper()) }
    private var uiRefresh: Runnable? = null

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY) onScreenChanged()
        }
    }

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        round.counterClockwise = settings.getBoolean("ccw", true)
        frameIntervalMs = if (settings.getBoolean("fast", true)) INTERVAL_FAST_MS else INTERVAL_NORMAL_MS
        getSystemService(DisplayManager::class.java).registerDisplayListener(displayListener, uiHandler)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createChannel()
        val n = Notification.Builder(this, channel)
            .setContentTitle("GapleArrow aktif")
            .setContentText("Screen analysis • Higgs Domino Island Gaple")
            .setSmallIcon(android.R.drawable.ic_menu_info_details).build()
        // FOREGROUND_SERVICE_TYPE_SPECIAL_USE only exists from API 34; older OS versions reject
        // type bits that are not in their known manifest mask, so only add it on 34+.
        val type = if (Build.VERSION.SDK_INT >= 34)
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        else ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        if (intent?.action != ACTION_START_CAPTURE) {
            // Without a granted projection token a mediaProjection FGS throws on API 34+.
            stopSelf()
            return START_NOT_STICKY
        }
        if (Build.VERSION.SDK_INT >= 29) startForeground(7, n, type) else startForeground(7, n)
        if (panel == null) showPanel()
        startCapture(intent)
        return START_NOT_STICKY
    }

    private fun createChannel() {
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(channel, "GapleArrow", NotificationManager.IMPORTANCE_LOW))
    }

    /** Ukuran layar fisik saat ini (ikut berputar). Dibaca langsung dari display agar akurat saat landscape. */
    private fun screenSize(): Pair<Int, Int> {
        val m = DisplayMetrics()
        val d = runCatching { getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY) }.getOrNull()
        if (d != null) {
            @Suppress("DEPRECATION") d.getRealMetrics(m)
            if (m.widthPixels > 0 && m.heightPixels > 0) return m.widthPixels to m.heightPixels
        }
        if (Build.VERSION.SDK_INT >= 30) {
            val b = wm.currentWindowMetrics.bounds
            return b.width() to b.height()
        }
        @Suppress("DEPRECATION") wm.defaultDisplay.getRealMetrics(m)
        return m.widthPixels to m.heightPixels
    }

    private fun updateStatus() {
        val text = listOf(cvStatus, ocrStatus).filter { it.isNotBlank() }.joinToString("\n")
        statusView?.post { statusView?.text = text }
    }

    // ===================== capture =====================

    private fun releaseCapture() {
        reader?.setOnImageAvailableListener(null, null)
        runCatching { display?.release() }
        display = null
        runCatching { reader?.close() }
        reader = null
        projCallback?.let { cb -> runCatching { projection?.unregisterCallback(cb) } }
        projCallback = null
        runCatching { projection?.stop() }
        projection = null
    }

    private fun ensureFrameThread() {
        if (frameThread != null) return
        val t = HandlerThread("gaple-frame").also { it.start() }
        frameThread = t
        frameHandler = Handler(t.looper)
    }

    private fun startCapture(i: Intent) {
        try {
            releaseCapture() // mulai ulang tidak boleh menumpuk proyeksi lama
            val data = if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
            else @Suppress("DEPRECATION") i.getParcelableExtra(EXTRA_RESULT_DATA) as? Intent
            val code = i.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
            if (data == null || code != Activity.RESULT_OK) {
                statusView?.text = "Izin capture tidak tersedia"; return
            }
            ensureFrameThread()
            val proj = (getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager).getMediaProjection(code, data)
            projection = proj
            // Android 14+ requires a registered callback BEFORE createVirtualDisplay, otherwise it throws.
            val cb = object : MediaProjection.Callback() {
                override fun onStop() {
                    if (!shuttingDown) { statusView?.post { statusView?.text = "Capture dihentikan oleh sistem" }; stopSelf() }
                }
            }
            projCallback = cb
            proj.registerCallback(cb, uiHandler)
            val (w, h) = screenSize()
            capW = w; capH = h
            val imageReader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
            reader = imageReader
            imageReader.setOnImageAvailableListener({ r -> onFrame(r) }, frameHandler)
            display = proj.createVirtualDisplay(
                "GapleArrowCapture", w, h, resources.displayMetrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, imageReader.surface, null, null
            )
            cvStatus = "Capture aktif • menunggu tampilan Higgs Domino Island"
            updateStatus()
        } catch (e: Exception) {
            statusView?.text = "Gagal memulai capture: ${e.message}"
        }
    }

    /** Layar diputar (mis. dari portrait ke landscape game): ukuran capture dan panel ikut disesuaikan. */
    private fun onScreenChanged() {
        if (shuttingDown) return
        val (w, h) = screenSize()
        val d = display
        if (d != null && (w != capW || h != capH)) {
            runCatching {
                val nr = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
                nr.setOnImageAvailableListener({ r -> onFrame(r) }, frameHandler)
                d.resize(w, h, resources.displayMetrics.densityDpi)
                d.surface = nr.surface
                val old = reader
                reader = nr
                old?.setOnImageAvailableListener(null, null)
                runCatching { old?.close() }
                capW = w; capH = h
                latestVisionAt = 0L
            }
        }
        val lp = panelParams
        val p = panel
        if (lp != null && p != null && !minimized && p.isAttachedToWindow) {
            lp.height = (h * 0.6f).toInt()
            wm.updateViewLayout(p, lp)
        }
    }

    // ===================== pemrosesan frame =====================

    /** Berjalan di thread latar: hanya fungsi murni (CV). Semua perubahan state dikirim ke thread utama. */
    private fun onFrame(r: ImageReader) {
        var image: Image? = null
        var frame: Bitmap? = null
        try {
            image = r.acquireLatestImage() ?: return
            // Throttle BEFORE building any bitmap: frames arrive at display rate (~60/s).
            val now = SystemClock.elapsedRealtime()
            if (now - lastFrameAt < frameIntervalMs) return
            lastFrameAt = now

            val plane = image.planes[0]
            val iw = image.width
            val ih = image.height
            val full = Bitmap.createBitmap(plane.rowStride / plane.pixelStride, ih, Bitmap.Config.ARGB_8888)
            full.copyPixelsFromBuffer(plane.buffer)
            val cropped = Bitmap.createBitmap(full, 0, 0, iw, ih)
            if (cropped !== full) full.recycle()
            frame = cropped

            val analysis = analyze(cropped, iw, ih)
            val panelImage = runCatching { RemainingPanelReader.prepare(cropped) }.getOrNull()
            uiHandler.post { if (!shuttingDown) onVision(analysis, now) }

            if (panelImage != null) {
                recognizer.process(InputImage.fromBitmap(panelImage, 0))
                    .addOnSuccessListener { res ->
                        RemainingPanelReader.parse(res.text)?.let {
                            remaining = it; remainingAt = now; round.onCounts(it, now)
                        }
                    }
                    .addOnCompleteListener { panelImage.recycle() }
            }
            val owner = cropped
            frame = null // bitmap kini dimiliki callback OCR
            recognizer.process(InputImage.fromBitmap(owner, 0))
                .addOnSuccessListener { result ->
                    val sample = result.textBlocks.take(5).joinToString(" • ") { it.text }.take(150)
                    // Posisi tulisan LEWAT menentukan pemain (avatar atas, kiri, kanan, atau sendiri).
                    val seats = result.textBlocks.filter { passDetection.detect(it.text) }.mapNotNull { block ->
                        val box = block.boundingBox ?: return@mapNotNull null
                        val x = box.exactCenterX() / iw
                        val y = box.exactCenterY() / ih
                        when {
                            y < 0.28f && x in 0.38f..0.62f -> PlayerPosition.TOP
                            x < 0.25f && y in 0.30f..0.62f -> PlayerPosition.LEFT
                            x > 0.75f && y in 0.30f..0.62f -> PlayerPosition.RIGHT
                            x < 0.25f && y > 0.65f -> PlayerPosition.SELF
                            else -> null
                        }
                    }.toSet()
                    round.onPasses(seats, now)
                    ocrStatus = "OCR: ${if (sample.isBlank()) "belum terbaca" else "aktif"}"
                    updateStatus()
                }
                .addOnFailureListener { ocrStatus = "OCR gagal"; updateStatus() }
                .addOnCompleteListener { if (!owner.isRecycled) owner.recycle() }
        } catch (_: Exception) {
            uiHandler.post { ocrStatus = "Frame gagal diproses"; updateStatus() }
            frame?.let { runCatching { if (!it.isRecycled) it.recycle() } }
        } finally {
            image?.close()
        }
    }

    private fun analyze(frame: Bitmap, iw: Int, ih: Int): FrameAnalysis = try {
        val savedHandRois = roiStore.hand().map { it.toRect(iw, ih) }
        val handRois = if (savedHandRois.size == 7) savedHandRois else autoHandLayout.locate(frame)
        val tableRois = roiStore.table().map { it.toRect(iw, ih) }
        if (handRois.isNotEmpty() || tableRois.isNotEmpty()) {
            val mode = if (savedHandRois.isNotEmpty() && savedHandRois.size == handRois.size) "ROI tersimpan" else "deteksi layout otomatis"
            FrameAnalysis(dominoVision.inspect(frame, handRois, tableRois), mode, false)
        } else FrameAnalysis(null, "", false)
    } catch (_: Exception) {
        FrameAnalysis(null, "", true)
    }

    /** Thread utama. */
    private fun onVision(a: FrameAnalysis, capturedAt: Long) {
        val v = a.vision
        if (a.failed) {
            latestVisionAt = 0L
            arrow?.recommendation = null
            arrow?.invalidate()
            cvStatus = "Pembacaan CV gagal; saran lama dibatalkan. Periksa tampilan/ROI."
        } else if (v == null) {
            latestVisionAt = 0L
            cvStatus = "Kartu tangan belum terdeteksi; saran dinonaktifkan sampai pembacaan baru valid."
        } else {
            latestVision = v
            latestVisionAt = capturedAt
            cvStatus = "CV ${a.mode}: ${v.handTiles.size} kartu • meja ${v.tableTiles.size} • ${v.note}"
            if (v.handTiles.isNotEmpty() && v.handTiles.all { it.confidence >= MIN_CONF }) {
                runCatching { round.onHand(v.handTiles.map { it.tile }, capturedAt) }
            }
        }
        updateStatus()
    }

    // ===================== model RL =====================

    /** Muat ulang bila model diganti dari menu saat overlay masih aktif. */
    private fun strategyEngine(): RlPolicyEngine {
        val stamp = modelStore.stamp()
        engine?.let { if (stamp == engineStamp) return it else it.close() }
        engineStamp = stamp
        hidden = null; hiddenVersion++; evalKey = ""; evalResult = null
        return RlPolicyEngine(this).also { engine = it }
    }

    private fun evaluateCached(snap: TableSnapshot, eng: RlPolicyEngine): RlResult? {
        val obs = Rl.buildObs(snap)
        val legal = Rl.legalMask(snap.hand, snap.left, snap.right)
        val key = "${java.util.Arrays.hashCode(obs)}|${java.util.Arrays.hashCode(legal)}|${modelStore.stamp()}|$hiddenVersion"
        if (key == evalKey) return evalResult
        evalKey = key
        evalHandKey = RoundTracker.handKey(snap.hand)
        evalResult = runCatching { eng.evaluate(obs, legal, hidden) }.getOrNull()
        return evalResult
    }

    private fun describe(snap: TableSnapshot, m: RlMove): String {
        val tile = Rl.tile(m.card)
        if (snap.boardEmpty) return "buka dengan $tile"
        val end = if (m.side == 0) snap.left else snap.right
        val side = when (round.sideOf(end)) {
            BoardSide.LEFT -> " (kiri)"
            BoardSide.RIGHT -> " (kanan)"
            null -> ""
        }
        return "$tile di ujung $end$side"
    }

    private fun bannerFor(snap: TableSnapshot, m: RlMove, label: String): String {
        val tile = Rl.tile(m.card)
        val core = if (snap.boardEmpty) "Buka dengan $tile" else "Pasang " + describe(snap, m)
        return "$core • $label"
    }

    private fun computeAdvice(fresh: Boolean, mine: List<DetectedTile>): Advice {
        if (!fresh || mine.isEmpty()) return Advice("Menunggu kartu terbaca jelas.")
        if (mine.any { it.confidence < MIN_CONF }) return Advice("Menunggu kartu terbaca jelas (keyakinan baca rendah).")
        val snap = round.snapshot() ?: return Advice(round.blocker() ?: "Menunggu data.")
        val eng = strategyEngine()
        val warn = if (snap.reliable) "" else "\n⚠ riwayat tidak lengkap, saran kurang akurat"
        if (eng.ready) {
            val res = evaluateCached(snap, eng)
            if (res != null) {
                if (res.mustPass) return Advice("SARAN MODEL RL\nTidak ada kartu cocok → pass$warn", banner = "PASS • tidak ada kartu cocok")
                val lines = res.moves.take(3).mapIndexed { i, m -> "${i + 1}. ${describe(snap, m)} (${(m.prob * 100).toInt()}%)" }
                val best = res.moves.first()
                val end = if (snap.boardEmpty) null else if (best.side == 0) snap.left else snap.right
                val label = "AI ${(best.prob * 100).toInt()}%"
                return Advice("SARAN MODEL RL\n" + lines.joinToString("\n") + warn, best.card, end, label, bannerFor(snap, best, label))
            }
        }
        // Cadangan hitungan sederhana (bukan AI), ditandai jelas.
        val why = eng.problem ?: "inferensi gagal"
        if (snap.boardEmpty) return Advice("Papan kosong. Model tidak aktif ($why).")
        val tiles = snap.hand.map { Rl.tile(it) }
        val moves = HandAdvisor.rank(tiles, snap.left, snap.right, snap.unseen)
        val head = "SARAN (hitungan, bukan AI) — model: $why\n"
        if (moves.isEmpty()) return Advice(head + "Tidak ada kartu cocok: pass.", banner = "PASS • tidak ada kartu cocok")
        val first = moves.first()
        return Advice(head + HandAdvisor.advise(tiles, snap.left, snap.right, snap.unseen) + warn,
            Rl.cardId(first.tile), first.end, "bukan AI", "Pasang ${first.tile} di ujung ${first.end} • bukan AI")
    }

    // ===================== panel =====================

    private fun setPanelFocusable(focusable: Boolean) {
        val c = panel ?: return
        val lp = panelParams ?: return
        lp.flags = if (focusable) lp.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
        else lp.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        if (c.isAttachedToWindow) wm.updateViewLayout(c, lp)
    }

    private fun remainingLine(handFresh: Boolean): String {
        val counts = remaining?.takeIf { SystemClock.elapsedRealtime() - remainingAt <= COUNTS_MAX_AGE_MS }
            ?: return "🔴 Sisa kartu lawan: belum terbaca"
        // Tiap angka hanya ada di 7 kartu, jadi tangan sendiri + sisa lawan tidak boleh lebih dari 7.
        val consistent = !handFresh || (0..6).all { n -> counts[n] + latestVision.handTiles.count { it.tile.matches(n) } <= 7 }
        val text = (0..6).joinToString("  ") { "$it=${counts[it]}" }
        return (if (consistent) "🟢" else "🔴") + " Sisa lawan: $text" + if (consistent) "" else " (tidak cocok, cek bacaan)"
    }

    private fun showPanel() {
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        fun input(hintText: String, size: Float = 12f) = EditText(this).apply {
            hint = hintText; textSize = size
            setSingleLine()
            setTextColor(Color.WHITE); setHintTextColor(Color.GRAY)
            setOnTouchListener { _, e -> if (e.action == MotionEvent.ACTION_DOWN) setPanelFocusable(true); false }
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(9), dp(7), dp(9), dp(7))
            setBackgroundColor(Color.argb(242, 13, 27, 54))
        }
        val title = TextView(this).apply { text = "GAPLEARROW v0.9.0 • by mier"; setTextColor(Color.WHITE); textSize = 14f }
        statusView = TextView(this).apply { text = "Capture belum dimulai"; setTextColor(Color.rgb(180, 210, 255)); textSize = 11f }
        val ends = input("Koreksi ujung meja kiri,kanan (opsional): 6,2")
        val result = TextView(this).apply { text = "Menunggu pembacaan otomatis layar"; setTextColor(Color.rgb(255, 220, 120)); textSize = 11f }

        fun button(label: String, action: () -> Unit) = Button(this).apply {
            text = label
            isAllCaps = false; setTextColor(Color.WHITE)
            setOnClickListener { setPanelFocusable(false); action(); uiRefresh?.run() }
        }
        // Hijau = aktif, biru = tidak aktif, oranye = sedang ditekan.
        fun paintButton(b: Button, active: Boolean) {
            if (b.tag == active) return
            b.tag = active
            fun box(color: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(8).toFloat(); setStroke(dp(1), Color.argb(90, 255, 255, 255)) }
            b.background = InsetDrawable(StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_pressed), box(Color.rgb(230, 140, 20)))
                addState(intArrayOf(), box(if (active) Color.rgb(30, 140, 70) else Color.rgb(48, 66, 105)))
            }, 0, dp(3), 0, dp(3))
        }

        val saveEnds = button("Simpan koreksi ujung meja") {
            try {
                val e = ends.text.toString().split(",").map { it.trim().toInt() }
                require(e.size == 2 && e.all { it in 0..6 }) { "Ujung meja harus dua angka 0-6" }
                round.setEnds(e[0], e[1])
                result.text = "Ujung meja diset ${e[0]} | ${e[1]}; pelacakan lanjut dari sini."
            } catch (ex: Exception) { result.text = "Format ujung meja tidak valid. Contoh: 6,2" }
        }
        var cand = emptyList<Pair<Int, Int>>()
        val cand1 = button("") { cand.getOrNull(0)?.let { round.resolveAmbiguous(it.first, it.second) } }
        val cand2 = button("") { cand.getOrNull(1)?.let { round.resolveAmbiguous(it.first, it.second) } }
        cand1.visibility = View.GONE; cand2.visibility = View.GONE
        val close = button("Tutup assistant") { stopSelf() }
        var minimize: () -> Unit = {}
        val minimizeButton = button("— Kecilkan") { minimize() }
        val indicators = TextView(this).apply { textSize = 12f; setTextColor(Color.WHITE); setPadding(0, dp(4), 0, dp(4)) }
        val roundView = TextView(this).apply { textSize = 11f; setTextColor(Color.rgb(200, 230, 200)) }
        val resetRound = button("Reset ronde") { round.reset(SystemClock.elapsedRealtime()) }
        val advice = TextView(this).apply { textSize = 13f; setTextColor(Color.rgb(255, 230, 130)) }
        fun dirLabel() = "Arah giliran: " + if (round.counterClockwise) "kanan→atas→kiri" else "kiri→atas→kanan"
        lateinit var dirButton: Button
        dirButton = button(dirLabel()) {
            round.counterClockwise = !round.counterClockwise
            settings.edit().putBoolean("ccw", round.counterClockwise).apply()
            dirButton.text = dirLabel()
            result.text = "Arah giliran diubah. Tekan Reset ronde bila ronde sudah berjalan."
        }
        fun speedLabel() = "Kecepatan baca: " + if (frameIntervalMs == INTERVAL_FAST_MS) "CEPAT (0,5 dtk)" else "NORMAL (0,9 dtk)"
        lateinit var speedButton: Button
        speedButton = button(speedLabel()) {
            val fast = frameIntervalMs != INTERVAL_FAST_MS
            frameIntervalMs = if (fast) INTERVAL_FAST_MS else INTERVAL_NORMAL_MS
            settings.edit().putBoolean("fast", fast).apply()
            speedButton.text = speedLabel()
            result.text = if (fast) "Baca cepat: langkah lawan jarang tercampur, tapi HP lebih berat/panas."
            else "Baca normal: lebih hemat baterai, langkah beruntun lebih sering tercampur."
        }
        lateinit var tipButton: Button
        tipButton = button("Saran di layar: NYALA") {
            screenTip = !screenTip
            tipButton.text = "Saran di layar: " + if (screenTip) "NYALA" else "MATI"
        }
        // Tampilan utama singkat; hal yang jarang dipakai dilipat di "Pengaturan".
        val settingsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        lateinit var settingsButton: Button
        settingsButton = button("⚙ Pengaturan ▾") {
            val open = settingsBox.visibility != View.VISIBLE
            settingsBox.visibility = if (open) View.VISIBLE else View.GONE
            settingsButton.text = if (open) "⚙ Pengaturan ▴" else "⚙ Pengaturan ▾"
        }
        listOf(dirButton, speedButton, ends, saveEnds, roundView, statusView!!).forEach { settingsBox.addView(it) }
        listOf(title, minimizeButton, advice, cand1, cand2, indicators, tipButton, resetRound, result, settingsButton, settingsBox, close)
            .forEach { root.addView(it) }
        val container = ScrollView(this).apply { addView(root); isFillViewport = false }

        val bubble = TextView(this).apply {
            text = "GA"; textSize = 16f; gravity = Gravity.CENTER; setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL; setColor(Color.argb(242, 13, 27, 54)); setStroke(dp(2), Color.YELLOW)
            }
            contentDescription = "Buka panel GapleArrow"
            visibility = View.GONE
        }
        // Satu window berisi dua tampilan, sehingga isi panel tetap tersimpan saat dikecilkan.
        val window = FrameLayout(this).apply {
            addView(container)
            addView(bubble, FrameLayout.LayoutParams(dp(52), dp(52)))
        }

        // NOT_TOUCH_MODAL: without it this window swallows every touch outside the panel and the game
        // underneath becomes unusable. NOT_FOCUSABLE is toggled off only while an input is being edited.
        val (_, screenH) = screenSize()
        val lp = WindowManager.LayoutParams(
            dp(295), (screenH * 0.6f).toInt(),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.END; x = dp(8); y = dp(90) }
        fun setMinimized(m: Boolean) {
            minimized = m
            if (m) {
                getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(window.windowToken, 0)
                window.clearFocus()
                setPanelFocusable(false)
            }
            container.visibility = if (m) View.GONE else View.VISIBLE
            bubble.visibility = if (m) View.VISIBLE else View.GONE
            lp.width = if (m) dp(52) else dp(295)
            lp.height = if (m) dp(52) else (screenSize().second * 0.6f).toInt()
            wm.updateViewLayout(window, lp)
        }
        minimize = { setMinimized(true) }
        bubble.setOnClickListener { setMinimized(false) }

        // Geser lewat judul atau gelembung; ketukan tanpa geser diteruskan sebagai klik.
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        val drag = object : View.OnTouchListener {
            var sx = 0f; var sy = 0f; var ox = 0; var oy = 0; var moved = false
            override fun onTouch(v: View, e: MotionEvent): Boolean {
                when (e.action) {
                    MotionEvent.ACTION_DOWN -> { sx = e.rawX; sy = e.rawY; ox = lp.x; oy = lp.y; moved = false }
                    MotionEvent.ACTION_MOVE -> {
                        if (abs(e.rawX - sx) > slop || abs(e.rawY - sy) > slop) moved = true
                        if (moved) {
                            lp.x = ox - (e.rawX - sx).toInt(); lp.y = oy + (e.rawY - sy).toInt()
                            wm.updateViewLayout(window, lp)
                        }
                    }
                    MotionEvent.ACTION_UP -> if (!moved) v.performClick()
                }
                return true
            }
        }
        title.setOnTouchListener(drag)
        bubble.setOnTouchListener(drag)
        val allButtons = listOf(tipButton, dirButton, speedButton, resetRound, minimizeButton, saveEnds, settingsButton, close)
        allButtons.forEach { paintButton(it, false) }
        paintButton(cand1, true); paintButton(cand2, true)

        uiRefresh = object : Runnable {
            override fun run() {
                if (shuttingDown) return
                val nowMs = SystemClock.elapsedRealtime()
                runCatching { round.flush(nowMs) }
                val fresh = latestVisionAt > 0 && nowMs - latestVisionAt <= VISION_MAX_AGE_MS
                val mine = if (fresh) latestVision.handTiles else emptyList()
                val capturing = display != null
                val eng = strategyEngine()
                val manual = arrow?.recommendation
                val adv = computeAdvice(fresh, mine)
                val ready = capturing && eng.ready && fresh && round.blocker() == null

                fun line(on: Boolean, text: String) = (if (on) "🟢 " else "🔴 ") + text
                indicators.text.toString().let { old ->
                    val summary = listOf(
                        line(capturing, "Capture layar: " + if (capturing) "AKTIF" else "MATI"),
                        line(eng.ready, "Model RL: " + (eng.problem ?: "TERPASANG (GRU ${eng.gruSize})")),
                        line(round.hasEnds(), "Ujung meja: " + round.endsText()),
                        line(mine.isNotEmpty(), "Kartu terbaca: ${mine.size}/7" + if (fresh) "" else " (tidak ada bacaan baru)"),
                        if (round.complete) "" else line(false, "Riwayat ronde TIDAK LENGKAP (saran kurang akurat)")
                    ).filter { it.isNotEmpty() }.joinToString("\n")
                    if (old != summary) indicators.text = summary
                }
                val log = remainingLine(fresh) + "\n" + round.summary()
                if (roundView.text.toString() != log) roundView.text = log
                if (advice.text.toString() != adv.text) advice.text = adv.text

                // Pilihan ujung saat ambigu.
                cand = if (round.isAmbiguous()) round.endCandidates() else emptyList()
                fun showCand(b: Button, p: Pair<Int, Int>?) {
                    if (p == null) { b.visibility = View.GONE; return }
                    b.visibility = View.VISIBLE
                    val t = "Ujung meja sebenarnya: ${p.first} | ${p.second}"
                    if (b.text.toString() != t) b.text = t
                }
                showCand(cand1, cand.getOrNull(0))
                showCand(cand2, cand.getOrNull(1))

                if (screenTip && adv.banner != null && mine.isNotEmpty()) ensureArrowView().showBanner(adv.banner)
                else arrow?.showBanner(null)
                paintButton(tipButton, screenTip)
                paintButton(dirButton, true)
                paintButton(speedButton, frameIntervalMs == INTERVAL_FAST_MS)
                if (screenTip && mine.isNotEmpty()) {
                    val (sw, sh) = screenSize()
                    ensureArrowView().showLabels(mine.map { card ->
                        Triple(card.bounds.centerX().toFloat() / sw, card.bounds.top.toFloat() / sh,
                            (if (Rl.cardId(card.tile) == adv.bestCard) "#1 " else "") + "${(card.confidence * 100).toInt()}%")
                    })
                } else arrow?.showLabels(emptyList())
                val idx = adv.bestCard?.let { c -> mine.indexOfFirst { Rl.cardId(it.tile) == c } } ?: -1
                val card = mine.getOrNull(idx)
                if (!screenTip || card == null || manual != null) arrow?.clearTip()
                else {
                    val (sw, sh) = screenSize()
                    val side = adv.bestEnd?.let { round.sideOf(it) }
                    val where = adv.bestEnd?.let { "ujung $it" } ?: "buka"
                    ensureArrowView().showTip(card.bounds.centerX().toFloat() / sw, card.bounds.top.toFloat() / sh, side,
                        "${card.tile} → $where • ${adv.label}")
                }
                paintButton(saveEnds, round.hasEnds())
                (bubble.background as GradientDrawable).setStroke(dp(3), if (ready) Color.GREEN else Color.RED)
                uiHandler.removeCallbacks(this)
                uiHandler.postDelayed(this, 500)
            }
        }.also { it.run() }

        round.onReset = {
            hidden = null; hiddenVersion++; evalKey = ""; evalResult = null
            arrow?.recommendation = null
            arrow?.clearTip()
            arrow?.invalidate()
            result.text = "Ronde baru / reset: riwayat dikosongkan."
        }
        // Memori GRU hanya maju bila gerakan benar-benar dimainkan (sama seperti saat training).
        round.onMyMove = { key ->
            val r = evalResult
            if (r != null && evalHandKey == key) { hidden = r.hiddenOut; hiddenVersion++ }
        }
        panel = window
        panelParams = lp
        wm.addView(window, lp)
    }

    private fun ensureArrowView(): ArrowView = arrow ?: ArrowView(this).also {
        arrow = it
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            // Android 12+: sentuhan hanya diteruskan ke game bila opasitas window <= 0,8.
            alpha = 0.8f
            if (Build.VERSION.SDK_INT >= 28) layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        wm.addView(it, params)
    }

    private fun showArrow(x: Float, y: Float, side: BoardSide) {
        val v = ensureArrowView()
        v.anchorX = x; v.anchorY = y; v.recommendation = side; v.invalidate()
    }

    override fun onDestroy() {
        shuttingDown = true
        uiRefresh?.let { uiHandler.removeCallbacks(it) }
        runCatching { getSystemService(DisplayManager::class.java).unregisterDisplayListener(displayListener) }
        runCatching { engine?.close() }
        releaseCapture()
        frameThread?.quitSafely()
        frameThread = null
        arrow?.let { runCatching { wm.removeView(it) } }
        panel?.let { runCatching { wm.removeView(it) } }
        runCatching { recognizer.close() }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}

class ArrowView(context: Context) : View(context) {
    var anchorX = .5f
    var anchorY = .8f
    var recommendation: BoardSide? = null
    private var banner: String? = null
    private val bannerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; isFakeBoldText = true; textAlign = Paint.Align.CENTER
    }
    private val bannerBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(200, 13, 27, 54) }
    private val bannerEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.YELLOW; style = Paint.Style.STROKE; strokeWidth = 2f * resources.displayMetrics.density
    }

    /** Banner saran di tengah layar (di atas area meja). null = sembunyikan. */
    fun showBanner(text: String?) {
        if (banner != text) { banner = text; invalidate() }
    }

    private var tip: Triple<Float, Float, BoardSide?>? = null
    private var tipText = ""
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = 18f * resources.displayMetrics.density; textAlign = Paint.Align.CENTER
        setShadowLayer(8f, 0f, 2f, Color.BLACK)
    }

    /** [side] null = sisi fisik belum pasti: panah lurus ke atas, arah dijelaskan lewat teks (nomor ujung). */
    fun showTip(x: Float, y: Float, side: BoardSide?, text: String) {
        val next = Triple(x, y, side)
        if (tip == next && tipText == text) return
        tip = next; tipText = text; invalidate()
    }

    fun clearTip() {
        if (tip != null) { tip = null; invalidate() }
    }

    private var labels = emptyList<Triple<Float, Float, String>>()
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = 12f * resources.displayMetrics.density; textAlign = Paint.Align.CENTER
        setShadowLayer(6f, 0f, 1f, Color.BLACK)
    }

    fun showLabels(list: List<Triple<Float, Float, String>>) {
        if (list != labels) { labels = list; invalidate() }
    }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.YELLOW; strokeWidth = 8f * resources.displayMetrics.density
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
        setShadowLayer(8f, 0f, 2f, Color.BLACK)
    }

    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        val d = resources.displayMetrics.density
        labels.forEach { (lx, ly, text) -> c.drawText(text, width * lx, height * ly - 5f * d, labelPaint) }
        banner?.let { t ->
            val maxW = width * 0.86f
            bannerPaint.textSize = 24f * d
            val w = bannerPaint.measureText(t)
            if (w > maxW) bannerPaint.textSize = 24f * d * maxW / w
            val tw = bannerPaint.measureText(t)
            val cx = width / 2f
            val baseline = height * 0.40f
            val pad = 14f * d
            val top = baseline + bannerPaint.fontMetrics.ascent - pad
            val bottom = baseline + bannerPaint.fontMetrics.descent + pad
            val r = RectF(cx - tw / 2f - pad * 1.5f, top, cx + tw / 2f + pad * 1.5f, bottom)
            c.drawRoundRect(r, 14f * d, 14f * d, bannerBg)
            c.drawRoundRect(r, 14f * d, 14f * d, bannerEdge)
            c.drawText(t, cx, baseline, bannerPaint)
        }
        val manual = recommendation
        val advice = if (manual == null) tip else null
        if (manual == null && advice == null) return
        val side: BoardSide? = manual ?: advice?.third
        val x = width * (advice?.first ?: anchorX)
        // Saran otomatis digambar di atas kartu agar titik kartu tidak tertutup.
        val y = if (advice != null) height * advice.second - 22f * d else height * anchorY
        if (advice != null) c.drawText(tipText, x, y - 82f * d, textPaint)
        if (side == null) {
            val dy = -70f * d
            c.drawLine(x, y, x, y + dy, paint)
            c.drawLine(x, y + dy, x - 22f * d, y + dy + 22f * d, paint)
            c.drawLine(x, y + dy, x + 22f * d, y + dy + 22f * d, paint)
            return
        }
        val dir = if (side == BoardSide.LEFT) -1f else 1f
        val dx = dir * 75f * d
        val dy = -70f * d
        c.drawLine(x, y, x + dx, y + dy, paint)
        c.drawLine(x + dx, y + dy, x + dx - dir * 22f * d, y + dy, paint)
        c.drawLine(x + dx, y + dy, x + dx, y + dy + 22f * d, paint)
    }
}
