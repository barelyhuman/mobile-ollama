package com.barelyhuman.kamal.ui

private const val MINUTE = 60_000L
private const val HOUR = 60 * MINUTE
private const val DAY = 24 * HOUR

/** The word a thread row shows in its status slot: the status, or how long ago it was updated. */
fun threadStateText(status: ThreadStatus?, updatedAt: Long, now: Long = System.currentTimeMillis()): String = when (status) {
    ThreadStatus.NeedsApproval -> "Approve"
    ThreadStatus.NewReply -> "New reply"
    ThreadStatus.Running -> "Running"
    ThreadStatus.Failed -> "Failed"
    ThreadStatus.Stopped -> "Stopped"
    ThreadStatus.Interrupted -> "Interrupted"
    null -> relativeAge(updatedAt, now)
}

/** "now", "5m", "3h", "1d", "2w", then "1y". A clock set backwards counts as "now". */
fun relativeAge(updatedAt: Long, now: Long): String {
    val ms = now - updatedAt
    return when {
        ms < MINUTE -> "now"
        ms < HOUR -> "${ms / MINUTE}m"
        ms < DAY -> "${ms / HOUR}h"
        ms < 7 * DAY -> "${ms / DAY}d"
        ms < 365 * DAY -> "${ms / (7 * DAY)}w"
        else -> "${ms / (365 * DAY)}y"
    }
}
