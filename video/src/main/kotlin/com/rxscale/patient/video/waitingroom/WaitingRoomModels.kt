package com.rxscale.patient.video.waitingroom

/**
 * The patient's place in the waiting room: from [WaitingRoomClient.register], or made from the
 * queue uid your backend got when it registered the patient through the Management API.
 *
 * @property queueUid the entry's uid. It is also the patient's credential for the entry: whoever
 *   has it can read the entry's status, leave it and add a phone number. Keep it in memory, do
 *   not log it.
 * @property visitReason the reason for the visit, as given at registration; the waiting-room
 *   screen shows it. `null` when there is none, or when you made the entry from a queue uid.
 *
 * [toString] leaves out [queueUid] and [visitReason]. Equality still compares both.
 */
public data class WaitingRoomEntry(
    public val queueUid: String,
    public val visitReason: String? = null,
) {
    override fun toString(): String = "WaitingRoomEntry(queueUid=<redacted>, visitReason=${redacted(visitReason)})"
}

/** Where a [WaitingRoomEntry] stands. */
public sealed class WaitingRoomStatus {
    /**
     * In the queue.
     *
     * @property position the place in the queue; `1` is next.
     * @property estimatedWaitMinutes the server's estimate; `0` when the patient is next.
     * @property doctorsOnline how many doctors are online for the shop now.
     */
    public data class Waiting(
        public val position: Int,
        public val estimatedWaitMinutes: Int,
        public val doctorsOnline: Int,
    ) : WaitingRoomStatus()

    /** A doctor took the patient: [WaitingRoomClient.joinPayload] gives the video call. */
    public data object Allocated : WaitingRoomStatus()

    /** The server ended the entry, because the app stopped reading its status. */
    public data object TimedOut : WaitingRoomStatus()

    /** The entry was left ([WaitingRoomClient.leave]) or cancelled by the practice. */
    public data object Cancelled : WaitingRoomStatus()
}

/** Whether no later status follows [this]: the entry has left the queue. */
internal val WaitingRoomStatus.isFinal: Boolean
    get() = this !is WaitingRoomStatus.Waiting

/**
 * The phone number of the patient behind an entry.
 *
 * @property hasPhone whether a number is on file.
 * @property maskedNumber the number on file with all but its last four digits hidden, e.g.
 *   `***0100`; `null` without a number.
 *
 * [toString] leaves out [maskedNumber].
 */
public data class WaitingRoomPhone(
    public val hasPhone: Boolean,
    public val maskedNumber: String?,
) {
    override fun toString(): String = "WaitingRoomPhone(hasPhone=$hasPhone, maskedNumber=${redacted(maskedNumber)})"
}

/** A doctor who is online for a shop's waiting room. */
public data class OnlineDoctor(
    public val uid: String,
    public val displayName: String?,
)

private fun redacted(value: String?): String = if (value == null) "null" else "<redacted>"
