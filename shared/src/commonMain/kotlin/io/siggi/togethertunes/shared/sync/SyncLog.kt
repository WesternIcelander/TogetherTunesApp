package io.siggi.togethertunes.shared.sync

/**
 * The sync diagnostics' log (PLAN.md A12 "music cuts out"): the sync engine's decisions (loads, seeks, scheduled
 * starts, rate changes, landings, switches, reloads), the clock sync's estimates and a status line every
 * [STATUS_EVERY_MS], so a gap in what is heard can be found in the platform's log afterwards. Each platform sets
 * [sink] once at start (Apple: `os_log`, category `sync`); without one nothing is formatted.
 *
 * [verbose] adds a line per sync tick (chatty, off by default). Lines never carry a URL, a token or a `sig`: sources
 * are logged by their file name only ([describeSource]-like), errors by their kind.
 */
object SyncLog {
    /** Where the lines go; null: nowhere (nothing is formatted). */
    var sink: ((String) -> Unit)? = null

    /** Also log every tick of the sync loop. */
    var verbose: Boolean = false

    /** How often (ms) the engine logs its status line while something plays. */
    const val STATUS_EVERY_MS = 5000.0

    val enabled: Boolean get() = sink != null

    /** Logs [message] (built only when there is a sink). */
    inline fun log(message: () -> String) {
        val s = sink ?: return
        s(message())
    }

    /** Logs [message] only when [verbose]. */
    inline fun tick(message: () -> String) {
        if (!verbose) return
        val s = sink ?: return
        s(message())
    }
}

/** [v] with one decimal (logs only). */
internal fun f1(v: Double?): String = when {
    v == null -> "-"
    !v.isFinite() -> v.toString()
    else -> {
        val r = kotlin.math.round(v * 10) / 10
        val s = r.toString()
        if (s.endsWith(".0")) s.dropLast(2) else s
    }
}
