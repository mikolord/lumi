package club.netcraze.phototv

/** Progress is counted in files. History from earlier batches never fills the new ring. */
internal data class MobileQueueProgress(
    val pending: Int, val finished: Int, val duplicates: Int, val errors: Int,
    val batchFinished: Int, val currentPending: Boolean
) {
    val total get() = batchFinished + pending

    fun percent(filePercent: Int, checking: Boolean): Int {
        if (pending == 0) return if (finished > 0) 100 else 0
        val current = if (currentPending && !checking) filePercent.coerceIn(0, 99) else 0
        return ((100L * batchFinished + current) / total).toInt().coerceIn(0, 99)
    }
}
