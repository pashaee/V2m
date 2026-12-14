package com.v2ray.ang.core

/**
 * HI-003: decides what to do with an input-validation result.
 *
 * Validation of a resolver hostname can need I/O, so the result arrives after the user may already have
 * edited the text or dismissed the dialog. Applying such a late result would either persist a value the
 * user replaced or close a dialog the user closed. Keeping the rule pure makes it testable without Compose.
 */
internal sealed interface InputDecision {
    /** The result belongs to the current text and the dialog is still open: persist it. */
    data class Apply(val value: String) : InputDecision

    /** The result belongs to the current text, but the value is invalid: keep the dialog open. */
    data object Reject : InputDecision

    /** The dialog was dismissed or the text changed: drop the result silently. */
    data object Ignore : InputDecision
}

internal object SettingsInputGate {

    fun decide(
        dialogOpen: Boolean,
        currentText: String,
        requestText: String,
        valid: Boolean,
    ): InputDecision = when {
        !dialogOpen || currentText != requestText -> InputDecision.Ignore
        valid -> InputDecision.Apply(requestText)
        else -> InputDecision.Reject
    }
}
