package com.denartes.nomad.dex

enum class PairingEvidence {
    NO_IDENTITY,
    UNKNOWN,
    PAIRING_FAILED,
    IDENTITY_CHANGED,
    CONFIRMED;

    val canAttemptConnection: Boolean
        get() = this == UNKNOWN || this == CONFIRMED

    companion object {
        fun from(
            identityPresent: Boolean,
            identityFingerprint: String?,
            recordedFingerprint: String?,
            failed: Boolean
        ): PairingEvidence =
            when {
                failed -> PAIRING_FAILED
                !identityPresent -> NO_IDENTITY
                identityFingerprint != null && recordedFingerprint == identityFingerprint -> CONFIRMED
                identityFingerprint != null && recordedFingerprint != null -> IDENTITY_CHANGED
                else -> UNKNOWN
            }
    }
}
