package com.voxyn.overlay

/**
 * Notch / Dynamic Island inline approval request inspired by Louis-CFM/coucou (MIT).
 * Keeps pending confirmations structured so both Dynamic Island and Voxi can display
 * Approve / Deny actions cleanly without blocking the pipeline thread.
 */
data class IslandApprovalRequest(
    val id: String,
    val title: String,
    val detail: String,
    val createdAtMs: Long = System.currentTimeMillis(),
    val timeoutMs: Long = DEFAULT_TIMEOUT_MS
) {
    fun isExpired(nowMs: Long = System.currentTimeMillis()): Boolean =
        nowMs - createdAtMs >= timeoutMs

    companion object {
        const val DEFAULT_TIMEOUT_MS = 30_000L
    }
}

enum class ApprovalDecision {
    APPROVED,
    DENIED,
    EXPIRED
}
