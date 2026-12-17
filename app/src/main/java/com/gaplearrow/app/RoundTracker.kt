package com.gaplearrow.app

/** Keadaan meja yang dibutuhkan model RL (lihat [Rl.buildObs]). Sudut pandang: kursi 0 = pengguna. */
class TableSnapshot(
    val hand: List<Int>,
    val played: BooleanArray,
    val boardEmpty: Boolean,
    val left: Int,
    val right: Int,
    val oppCount: IntArray,
    val passedMask: Long,
    val lastAct: IntArray,
    val unseen: IntArray,
    val reliable: Boolean
)

/**
 * Melacak satu ronde dari pembacaan layar: kartu keluar, ujung meja, giliran/kursi lawan, dan pass.
 *
 * Rancangan (logika intinya diuji terhadap environment Gaple notebook: pada pembacaan sempurna,
 * observasi identik di ribuan keputusan):
 * - Pembacaan tangan / angka sisa lawan harus stabil dua kali berturut-turut; waktu pertama terlihat
 *   disimpan, lalu semua kejadian diproses berurutan menurut waktu setelah [SETTLE_MS] agar urutan
 *   antar sumber (CV tangan, OCR angka, OCR "LEWAT") benar.
 * - Ujung meja dilacak sebagai himpunan hipotesis. Sisi yang dipilih lawan tak terlihat, sehingga
 *   kartu yang persis sama dengan kedua ujung menghasilkan dua kemungkinan (ambigu) sampai langkah
 *   berikutnya memperjelas atau pengguna memilih. Tiap hipotesis membawa catatan pass-nya sendiri.
 * - Kursi lawan: urutan giliran tetap (kursi 1,2,3 setelah pengguna). Langkah lawan dihubungkan ke
 *   kursi lewat penunjuk giliran; kursi yang dilompati dianggap pass.
 * Semua pemanggil memakai satu thread (main).
 */
class RoundTracker {
    companion object {
        const val SETTLE_MS = 1400L
        private const val INIT_WAIT_MS = 3500L
        private const val MAX_HYP = 16
        private const val EV_MY_PLAY = 0
        private const val EV_OPP_PLAY = 1
        private const val EV_PASS = 2
        private const val EV_INCOMPLETE = 3

        fun handKey(cards: Collection<Int>): String = cards.sorted().joinToString(",")
    }

    private data class Hyp(val l: Int, val r: Int, val mask: Long)
    private class Ev(val t: Long, val kind: Int, val a: Int)
    private enum class Board { EMPTY, KNOWN, UNKNOWN }
    private enum class Phase { WAIT_INIT, ACTIVE }

    // ---- pengaturan & callback ----
    /** true: urutan giliran setelah pengguna = kanan -> atas -> kiri. */
    var counterClockwise = true
    /** Dipanggil saat riwayat dikosongkan (ronde baru / reset). */
    var onReset: () -> Unit = {}
    /** Dipanggil saat gerakan pengguna (main/pass) terdeteksi; argumen = kunci tangan sebelum gerakan. */
    var onMyMove: (String) -> Unit = {}

    // ---- pembacaan mentah ----
    private var pendingHand: Set<Int>? = null
    private var pendingHandAt = 0L
    private var hand: Set<Int>? = null
    private var pendingCounts: List<Int>? = null
    private var pendingCountsAt = 0L
    private var counts: List<Int>? = null
    private var visiblePasses: Set<PlayerPosition> = emptySet()

    // ---- keadaan ronde ----
    private var phase = Phase.WAIT_INIT
    private var waitSince = -1L
    private var board = Board.UNKNOWN
    private var hyps: Set<Hyp> = emptySet()
    private var carry = 0L
    private val played = BooleanArray(Rl.N_CARDS)
    private val playLog = ArrayList<Pair<Int, String>>()
    private val passLog = ArrayList<String>()
    private val lastAct = IntArray(3) { -1 }
    private val oppPlays = IntArray(3)
    private val unknown = ArrayList<Int>()
    private var pointer = -1
    private val queue = ArrayList<Ev>()
    var complete = true
        private set

    // ================= pintu masuk pembacaan =================

    fun reset(now: Long) = startNewRound(now)

    fun onHand(tiles: List<DominoTile>, now: Long) {
        val cur = tiles.map { Rl.cardId(it) }.toSet()
        if (cur.isEmpty() || cur.size != tiles.size) return
        if (cur != pendingHand) { pendingHand = cur; pendingHandAt = now; return }
        val old = hand
        if (cur == old) return
        val t = pendingHandAt
        if (old == null) { hand = cur; maybeInit(now); return }
        val gone = old - cur
        val added = cur - old
        when {
            added.isEmpty() && gone.size == 1 && phase == Phase.ACTIVE -> {
                val card = gone.first()
                hand = cur
                played[card] = true
                playLog.add(card to "Saya")
                onMyMove(handKey(old))
                emit(t, EV_MY_PLAY, card)
            }
            added.isEmpty() -> {
                hand = cur
                if (phase == Phase.ACTIVE) emit(t, EV_INCOMPLETE, 0) else maybeInit(now)
            }
            gone.isEmpty() -> { hand = cur; maybeInit(now) }   // deteksi tangan makin lengkap
            added.size >= 4 && cur.size >= 5 -> {              // dibagi ulang
                startNewRound(now)
                hand = cur
                maybeInit(now)
            }
            else -> Unit                                       // salah baca sementara: abaikan
        }
    }

    fun onCounts(read: IntArray, now: Long) {
        if (read.size != 7) return
        val cur = read.toList()
        if (cur != pendingCounts) { pendingCounts = cur; pendingCountsAt = now; return }
        val old = counts
        if (cur == old) return
        val t = pendingCountsAt
        if (old == null) { counts = cur; maybeInit(now); return }
        if ((0..6).any { cur[it] > old[it] }) {                // angka sisa naik = kartu dibagi ulang
            startNewRound(now)
            counts = cur
            maybeInit(now)
            return
        }
        counts = cur
        if (phase != Phase.ACTIVE) { maybeInit(now); return }
        val d = IntArray(7) { old[it] - cur[it] }
        val card = explain(d)
        if (card != null) {
            played[card] = true
            playLog.add(card to "Lawan")
            emit(t, EV_OPP_PLAY, card)
        } else emit(t, EV_INCOMPLETE, 0)
    }

    fun onPasses(visible: Set<PlayerPosition>, now: Long) {
        val fresh = visible - visiblePasses
        visiblePasses = visible
        if (phase != Phase.ACTIVE) return
        for (p in fresh) {
            val seat = seatOf(p)
            if (seat < 0) continue
            if (seat == 0) hand?.let { onMyMove(handKey(it)) }
            emit(now, EV_PASS, seat)
        }
    }

    /** Isi manual ujung meja (kiri, kanan seperti terlihat di layar). Menyelesaikan ambigu. */
    fun setEnds(left: Int, right: Int) {
        require(left in 0..6 && right in 0..6)
        if (phase == Phase.WAIT_INIT) { phase = Phase.ACTIVE; complete = false }
        board = Board.KNOWN
        hyps = setOf(Hyp(left, right, carry))
        carry = 0L
        queue.clear()
    }

    /** Pilih salah satu kemungkinan ujung saat ambigu (pasangan tak berurut). */
    fun resolveAmbiguous(a: Int, b: Int) {
        val lo = minOf(a, b)
        val hi = maxOf(a, b)
        val keep = hyps.filter { minOf(it.l, it.r) == lo && maxOf(it.l, it.r) == hi }.toSet()
        if (keep.isNotEmpty()) hyps = keep
    }

    /** Proses kejadian yang sudah lewat masa tunggu. Panggil berkala. */
    fun flush(now: Long) {
        if (phase == Phase.WAIT_INIT) maybeInit(now)
        while (queue.isNotEmpty() && now - queue[0].t >= SETTLE_MS) apply(queue.removeAt(0))
    }

    // ================= hasil untuk UI / model =================

    /** Alasan model belum bisa dijalankan; null bila siap. */
    fun blocker(): String? = when {
        phase == Phase.WAIT_INIT -> "Membaca awal ronde…"
        hand.isNullOrEmpty() -> "Menunggu kartu tangan terbaca stabil."
        queue.isNotEmpty() -> "Memastikan langkah terakhir terbaca…"
        board == Board.UNKNOWN -> "Ujung meja belum diketahui: isi manual."
        board == Board.KNOWN && unique() == null -> "Ujung meja ambigu: pilih salah satu."
        else -> null
    }

    fun snapshot(): TableSnapshot? {
        if (blocker() != null) return null
        val h = hand ?: return null
        var left = -1
        var right = -1
        var mask = 0L
        if (board == Board.KNOWN) {
            val u = unique() ?: return null
            left = u.l; right = u.r; mask = u.mask
        }
        // Langkah lawan yang kursinya belum diketahui: anggap giliran pengguna sekarang,
        // jadi mereka adalah kursi tepat sebelum pengguna.
        val cnt = IntArray(3) { 7 - oppPlays[it] }
        val la = lastAct.copyOf()
        var reliable = complete
        val k = unknown.size
        if (k > 0) {
            val seats = (0 until k).map { ((0 - k + it) % 4 + 4) % 4 }
            if (k <= 3 && !seats.contains(0)) {
                for (i in 0 until k) { cnt[seats[i] - 1]--; la[seats[i] - 1] = unknown[i] }
            } else {
                reliable = false
                for (i in 0 until k) {
                    var j = 0
                    for (x in 1..2) if (cnt[x] > cnt[j]) j = x
                    cnt[j]--
                }
            }
        }
        val unseen = IntArray(7)
        val panel = counts
        if (panel != null) {
            for (n in 0..6) unseen[n] = panel[n]
        } else {
            for (c in 0 until Rl.N_CARDS) {
                if (played[c] || h.contains(c)) continue
                for (n in 0..6) if (Rl.matches(c, n)) unseen[n]++
            }
        }
        return TableSnapshot(h.sorted(), played.copyOf(), board == Board.EMPTY, left, right, cnt, mask, la, unseen, reliable)
    }

    /** Sisi fisik (kiri/kanan) untuk ujung bernomor [end]; null bila tak bisa dipastikan. */
    fun sideOf(end: Int): BoardSide? {
        if (board != Board.KNOWN || unique() == null) return null
        var result: BoardSide? = null
        for (h in hyps) {
            val s = when {
                h.l == end && h.r != end -> BoardSide.LEFT
                h.r == end && h.l != end -> BoardSide.RIGHT
                else -> return null
            }
            if (result == null) result = s else if (result != s) return null
        }
        return result
    }

    /** Pasangan ujung (tak berurut) yang masih mungkin; berisi >1 hanya saat ambigu. */
    fun endCandidates(): List<Pair<Int, Int>> =
        hyps.map { minOf(it.l, it.r) to maxOf(it.l, it.r) }.distinct()

    fun isAmbiguous(): Boolean = board == Board.KNOWN && unique() == null

    fun endsText(): String = when (board) {
        Board.EMPTY -> "papan kosong"
        Board.UNKNOWN -> "BELUM DIKETAHUI"
        Board.KNOWN -> {
            val u = unique()
            if (u != null) "${u.l} | ${u.r}"
            else "ambigu: " + endCandidates().joinToString(" / ") { "${it.first},${it.second}" }
        }
    }

    fun hasEnds(): Boolean = board == Board.EMPTY || (board == Board.KNOWN && unique() != null)

    fun handCards(): List<Int> = (hand ?: emptySet()).sorted()

    fun playedTiles(): List<DominoTile> = playLog.map { Rl.tile(it.first) }

    fun summary(): String =
        "Kartu keluar (${playLog.size})" + (if (complete) "" else " • TIDAK LENGKAP") + ": " +
            playLog.joinToString(", ") { "${Rl.tile(it.first)} ${it.second}" }.ifEmpty { "-" } +
            "\nGiliran dilompati: " + passLog.takeLast(6).joinToString(", ").ifEmpty { "-" }

    // ================= internal =================

    private fun seatOf(p: PlayerPosition): Int = when (p) {
        PlayerPosition.SELF -> 0
        PlayerPosition.RIGHT -> if (counterClockwise) 1 else 3
        PlayerPosition.TOP -> 2
        PlayerPosition.LEFT -> if (counterClockwise) 3 else 1
        PlayerPosition.UNKNOWN -> -1
    }

    private fun seatName(seat: Int): String = when (seat) {
        0 -> "Saya"
        1 -> if (counterClockwise) "Kanan" else "Kiri"
        2 -> "Atas"
        else -> if (counterClockwise) "Kiri" else "Kanan"
    }

    private fun emit(t: Long, kind: Int, a: Int) {
        queue.add(Ev(t, kind, a))
        queue.sortBy { it.t }
    }

    private fun startNewRound(now: Long) {
        board = Board.UNKNOWN
        hyps = emptySet()
        carry = 0L
        played.fill(false)
        playLog.clear()
        passLog.clear()
        lastAct.fill(-1)
        oppPlays.fill(0)
        unknown.clear()
        pointer = -1
        queue.clear()
        complete = true
        phase = Phase.WAIT_INIT
        waitSince = now
        visiblePasses = emptySet()
        onReset()
    }

    /** Awal ronde terbukti bila tangan 7 kartu dan angka sisa lawan + tangan = 7 untuk tiap angka. */
    private fun maybeInit(now: Long) {
        if (phase != Phase.WAIT_INIT) return
        val h = hand ?: return
        if (waitSince < 0) waitSince = now
        val c = counts
        val consistent = c != null && h.size == 7 &&
            (0..6).all { n -> c[n] + h.count { card -> Rl.matches(card, n) } == 7 }
        if (consistent) {
            phase = Phase.ACTIVE; board = Board.EMPTY; complete = true
        } else if (now - waitSince >= INIT_WAIT_MS) {
            phase = Phase.ACTIVE; board = Board.UNKNOWN; complete = false
        }
    }

    /** Uraikan penurunan angka sisa lawan menjadi satu kartu; null bila tak pasti. */
    private fun explain(d: IntArray): Int? {
        if (d.any { it < 0 }) return null
        val nz = (0..6).filter { d[it] != 0 }
        val mine = hand
        fun avail(c: Int) = !played[c] && (mine == null || !mine.contains(c))
        if (nz.size == 1 && d[nz[0]] == 1) {
            val c = Rl.cardId(nz[0], nz[0])
            return if (avail(c)) c else null
        }
        if (nz.size == 2 && d[nz[0]] == 1 && d[nz[1]] == 1) {
            val c = Rl.cardId(nz[0], nz[1])
            return if (avail(c)) c else null
        }
        return null
    }

    private fun classes(): Set<Hyp> =
        hyps.map { Hyp(minOf(it.l, it.r), maxOf(it.l, it.r), it.mask) }.toSet()

    private fun unique(): Hyp? {
        if (board != Board.KNOWN) return null
        val c = classes()
        return if (c.size == 1) c.first() else null
    }

    private fun loseBoard() {
        val c = classes()
        carry = if (c.size == 1) c.first().mask else 0L
        board = Board.UNKNOWN
        hyps = emptySet()
    }

    private fun applyBoard(card: Int) {
        val a = Rl.tile(card).a
        val b = Rl.tile(card).b
        if (board == Board.EMPTY) {
            hyps = setOf(Hyp(a, b, 0L), Hyp(b, a, 0L))
            board = Board.KNOWN
            return
        }
        if (board != Board.KNOWN) return
        val next = HashSet<Hyp>()
        for (h in hyps) {
            if (a == h.l || b == h.l) next.add(Hyp(if (a == h.l) b else a, h.r, h.mask))
            if (a == h.r || b == h.r) next.add(Hyp(h.l, if (a == h.r) b else a, h.mask))
        }
        if (next.isEmpty() || next.size > MAX_HYP) loseBoard() else hyps = next
    }

    private fun markPass(seat: Int) {
        if (seat == 0) return
        if (board == Board.KNOWN) {
            val base = (seat - 1) * 7
            hyps = hyps.map {
                Hyp(it.l, it.r, it.mask or (1L shl (base + it.l)) or (1L shl (base + it.r)))
            }.toSet()
        }
        lastAct[seat - 1] = Rl.LAST_PASS
    }

    /** Kursi antara penunjuk giliran dan [actor] pasti pass (langkah main selalu terlihat). */
    private fun settleTo(actor: Int) {
        if (pointer < 0 || !complete) return
        var s = pointer
        var guard = 0
        while (s != actor && guard < 4) {
            if (board != Board.EMPTY) {
                markPass(s)
                if (s != 0) passLog.add(seatName(s) + " (disimpulkan)")
            }
            s = (s + 1) % 4
            guard++
        }
    }

    private fun resolveUnknown(actor: Int) {
        val k = unknown.size
        if (k == 0) return
        val seats = (0 until k).map { ((actor - k + it) % 4 + 4) % 4 }
        if (k <= 3 && !seats.contains(0)) {
            for (i in 0 until k) {
                oppPlays[seats[i] - 1]++
                lastAct[seats[i] - 1] = unknown[i]
            }
        } else complete = false
        unknown.clear()
    }

    private fun apply(e: Ev) {
        when (e.kind) {
            EV_MY_PLAY -> {
                resolveUnknown(0)
                settleTo(0)
                applyBoard(e.a)
                pointer = 1
            }
            EV_OPP_PLAY -> {
                if (pointer == 0) pointer = 1                 // giliran saya terlewat tanpa main = saya pass
                val seat = pointer
                if (seat >= 1) {
                    oppPlays[seat - 1]++
                    lastAct[seat - 1] = e.a
                    pointer = (seat + 1) % 4
                } else unknown.add(e.a)
                applyBoard(e.a)
            }
            EV_PASS -> {
                if (board == Board.EMPTY) return              // papan kosong tak mungkin ada pass: salah baca
                resolveUnknown(e.a)
                settleTo(e.a)
                if (e.a != 0) passLog.add(seatName(e.a))
                markPass(e.a)
                pointer = (e.a + 1) % 4
            }
            else -> {
                complete = false
                loseBoard()
                unknown.clear()
                pointer = -1
            }
        }
    }
}
