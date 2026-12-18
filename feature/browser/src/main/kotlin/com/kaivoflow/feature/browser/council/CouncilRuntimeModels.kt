package com.kaivoflow.feature.browser.council

import kotlinx.serialization.Serializable

/**
 * Durable, provider-agnostic contract for one AI Council delivery.
 *
 * A provider website is an independent session. The Council runtime owns delivery,
 * response collection and failure reporting; it never assumes a message was sent
 * merely because JavaScript was evaluated.
 */
@Serializable
enum class CouncilDeliveryStatus {
    QUEUED,
    PREPARING,
    AWAITING_LOGIN,
    AWAITING_HUMAN,
    SENDING,
    SENT,
    RECEIVING,
    COMPLETED,
    CAPTCHA_REQUIRED,
    RATE_LIMITED,
    TIMED_OUT,
    FAILED,
    CANCELLED;

    val isTerminal: Boolean
        get() = this in setOf(COMPLETED, CAPTCHA_REQUIRED, RATE_LIMITED, TIMED_OUT, FAILED, CANCELLED)
}

@Serializable
enum class CouncilMessageKind {
    USER_TASK,
    CHAIR_INSTRUCTION,
    MEMBER_REQUEST,
    MEMBER_RESPONSE,
    CHAIR_UPDATE,
    SYSTEM
}

@Serializable
enum class CouncilFailureCode {
    TAB_MISSING,
    TAB_CLOSED,
    PAGE_NOT_READY,
    NOT_SIGNED_IN,
    CAPTCHA,
    RATE_LIMIT,
    COMPOSER_NOT_FOUND,
    SEND_NOT_CONFIRMED,
    RESPONSE_TIMEOUT,
    PROVIDER_ERROR,
    NAVIGATION_CHANGED,
    USER_CANCELLED,
    UNKNOWN
}

@Serializable
data class CouncilProviderSession(
    val providerId: String,
    val tabId: String,
    val displayName: String,
    val role: String = "Specialist",
    val enabled: Boolean = true,
    val lastKnownUrl: String = "",
    val status: CouncilDeliveryStatus = CouncilDeliveryStatus.QUEUED,
    val lastError: CouncilFailureCode? = null,
    val lastActivityAt: Long = 0L
)

@Serializable
data class CouncilMessageRecord(
    val id: String,
    val threadId: String,
    val kind: CouncilMessageKind,
    val senderId: String? = null,
    val recipientId: String? = null,
    val body: String,
    val status: CouncilDeliveryStatus = CouncilDeliveryStatus.QUEUED,
    val parentMessageId: String? = null,
    val failureCode: CouncilFailureCode? = null,
    val createdAt: Long,
    val updatedAt: Long = createdAt
)

@Serializable
data class CouncilThread(
    val id: String,
    val title: String,
    val chairProviderId: String,
    val memberProviderIds: List<String>,
    val messages: List<CouncilMessageRecord> = emptyList(),
    val createdAt: Long,
    val updatedAt: Long = createdAt
)

/**
 * Explicit transition guard. Terminal outcomes cannot silently become successful;
 * a retry must create a new delivery attempt so the timeline remains auditable.
 */
object CouncilDeliveryTransitions {
    private val allowed = mapOf(
        CouncilDeliveryStatus.QUEUED to setOf(CouncilDeliveryStatus.PREPARING, CouncilDeliveryStatus.CANCELLED),
        CouncilDeliveryStatus.PREPARING to setOf(
            CouncilDeliveryStatus.AWAITING_LOGIN,
            CouncilDeliveryStatus.AWAITING_HUMAN,
            CouncilDeliveryStatus.SENDING,
            CouncilDeliveryStatus.CAPTCHA_REQUIRED,
            CouncilDeliveryStatus.RATE_LIMITED,
            CouncilDeliveryStatus.FAILED,
            CouncilDeliveryStatus.CANCELLED
        ),
        CouncilDeliveryStatus.AWAITING_LOGIN to setOf(
            CouncilDeliveryStatus.PREPARING,
            CouncilDeliveryStatus.CANCELLED,
            CouncilDeliveryStatus.TIMED_OUT
        ),
        CouncilDeliveryStatus.AWAITING_HUMAN to setOf(
            CouncilDeliveryStatus.PREPARING,
            CouncilDeliveryStatus.CANCELLED,
            CouncilDeliveryStatus.TIMED_OUT
        ),
        CouncilDeliveryStatus.SENDING to setOf(
            CouncilDeliveryStatus.SENT,
            CouncilDeliveryStatus.FAILED,
            CouncilDeliveryStatus.CAPTCHA_REQUIRED,
            CouncilDeliveryStatus.RATE_LIMITED,
            CouncilDeliveryStatus.TIMED_OUT,
            CouncilDeliveryStatus.CANCELLED
        ),
        CouncilDeliveryStatus.SENT to setOf(
            CouncilDeliveryStatus.RECEIVING,
            CouncilDeliveryStatus.COMPLETED,
            CouncilDeliveryStatus.FAILED,
            CouncilDeliveryStatus.CAPTCHA_REQUIRED,
            CouncilDeliveryStatus.RATE_LIMITED,
            CouncilDeliveryStatus.TIMED_OUT,
            CouncilDeliveryStatus.CANCELLED
        ),
        CouncilDeliveryStatus.RECEIVING to setOf(
            CouncilDeliveryStatus.RECEIVING,
            CouncilDeliveryStatus.COMPLETED,
            CouncilDeliveryStatus.FAILED,
            CouncilDeliveryStatus.CAPTCHA_REQUIRED,
            CouncilDeliveryStatus.RATE_LIMITED,
            CouncilDeliveryStatus.TIMED_OUT,
            CouncilDeliveryStatus.CANCELLED
        )
    )

    fun canTransition(from: CouncilDeliveryStatus, to: CouncilDeliveryStatus): Boolean =
        to in allowed[from].orEmpty()

    fun requireTransition(from: CouncilDeliveryStatus, to: CouncilDeliveryStatus) {
        require(canTransition(from, to)) {
            "Invalid Council delivery transition: $from -> $to. Create a new attempt to retry a terminal delivery."
        }
    }
}
