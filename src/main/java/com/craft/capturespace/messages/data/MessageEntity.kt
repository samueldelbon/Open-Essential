package com.craft.capturespace.messages.data

/** Lifecycle of a captured message inside Open Essential. */
enum class MessageStatus {
    PENDING,
    SNOOZED,
    DONE,
}

/**
 * A message captured from an allowed notification (WhatsApp, Messages, Telegram and clients).
 * Kept entirely on device in space.db.
 */
data class MessageEntity(
    val id: Long = 0,
    val packageName: String,
    val sender: String,
    val text: String,
    val timestamp: Long,
    val status: MessageStatus = MessageStatus.PENDING,
    val snoozeUntil: Long? = null,
)
