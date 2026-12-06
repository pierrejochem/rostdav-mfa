package app.rustmfa.vault

/** Thrown for an unusable otpauth URI. The message carries only the reason, never the URI or secret. */
class OtpAuthException(val reason: Reason) : Exception("invalid otpauth URI: $reason") {
    enum class Reason {
        NotOtpAuth,
        UnknownType,
        MissingSecret,
        BadSecret,
        BadDigits,
        BadPeriod,
        MissingCounter,
        BadCounter,
        BadAlgorithm,
        MissingLabel,
        BadEncoding,
    }
}

/** Not a rostdav-mfa backup, unknown version or algorithm, hostile parameters, or a passphrase too short on export. */
class BackupFormatException(message: String) : Exception(message)

/** Wrong passphrase or damaged file; the two cannot be told apart. */
class BackupDecryptException : Exception("wrong passphrase or damaged file")

/** The vault is locked or was never loaded. */
class VaultLockedException : Exception("vault is locked")

/**
 * The Keystore authentication window is not open. [lockedOut] is true when the prompt failed because biometrics are
 * locked out (too many attempts). [afterPrompt] is true when the prompt succeeded and the vault still needed
 * authentication for the second time in a row (seen on API 28, where the Keystore can reject the key after a
 * confirmed fingerprint). The message is the same in every case.
 */
class VaultAuthRequiredException(val lockedOut: Boolean = false, val afterPrompt: Boolean = false) :
    Exception("authentication required")

/** The vault blob is damaged, truncated, or not encrypted under this data key. */
class VaultCorruptException : Exception("vault data is corrupt")

/** A vault blob exists but the wrapped data key is gone. */
class VaultKeyLostException : Exception("vault key is lost")
