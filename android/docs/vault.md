# Vault core

The vault keeps the user's own TOTP and HOTP accounts (the seeds of other services) on the phone. This document covers the core (the storage, the crypto and the session) and, at the end, the screens built on it.

## Module layout

`:vault` is a plain JVM module, package `app.rustmfa.vault`, with no Android dependency. Its only crypto dependency is Bouncy Castle `bcprov-jdk18on`, used for Argon2id. AES-GCM comes from the JDK.

- `OtpAccount`, `OtpType`, `OtpAlgorithm`: the account model. The secret is a byte array, `toString` redacts it. Checks: secret not empty, digits 6 or 8, period 1 to 3600, counter not negative. An `OtpAccount` shares the secret array it is given; it does not copy it. `VaultSession` keeps its own copies.
- `Base32`, `Otp` (RFC 6238 and RFC 4226), `OtpAuthUri` (parse and build `otpauth://` URIs, errors as `OtpAuthException`). The parsing rules are in the next section. `Otp.hotp` accepts only 6 or 8 digits. `Otp.secondsLeft` uses a floor modulo, so a negative time still gives 1 to `period`.
- `VaultKdf` (Argon2id, version 0x13), `VaultCipher` (AES-256-GCM, 128-bit tag, key 32 bytes, nonce 12 bytes).
- `VaultAccountsJson`: the account list as UTF-8 JSON `{"v":1,"accounts":[...]}` with base32 secrets. It is the plaintext of both the vault blob and the backup.
- `VaultBackup`: export and import of the passphrase-encrypted backup file.
- `SeedStore`, `KeyWrapper`, `BlobStore` (interfaces), `EncryptedSeedStore`, `VaultSession`.

The app package `app.rustmfa.android.vault` (in `:app`) holds the Android parts:

- `KeystoreKeyWrapper`: the `KeyWrapper` on an AES-256-GCM key in the Android Keystore.
- `DataStoreBlobStore`: the `BlobStore` on a Preferences DataStore file, bytes as base64 under one key.
- `VaultRepository`: `unlock()`, `appLeft()`, `appReturned()`, `lock()` and `reset()` around a `VaultSession`.
- `BiometricUnlocker`: the prompt that opens the Keystore window.
- `AppContainer.vault` wires these together with `SystemClock::elapsedRealtime` as the clock. `AppContainer.authenticator` is the suspend function the UI sets (it should call `BiometricUnlocker.authenticate`); until it is set, an unlock fails with `VaultAuthRequiredException`.

## otpauth URIs and Base32

`OtpAuthUri.parse` reads `otpauth://<type>/<label>?<parameters>`. The scheme is matched without regard to case, and a `#` fragment is dropped.

- Type: `totp` or `hotp`, in any case.
- Parameters: `secret` (required), `issuer`, `algorithm` (`SHA1`, `SHA256`, `SHA512`, any case; default SHA1), `digits` (6 or 8; default 6), `period` (1 to 3600; default 30), `counter` (required for HOTP, not negative). Unknown parameters are ignored. If a parameter appears more than once, the first one wins.
- Label: the issuer and the account name are split at the first literal `:`. If the label has no literal colon, the first `%3A` (any case) splits it instead. Spaces after the separator are dropped from the account name. An empty account name is rejected (`MissingLabel`).
- Issuer: a non-empty `issuer` parameter replaces the label prefix. The two are not compared: when they differ, the parameter wins. An empty `issuer` parameter is ignored and the label prefix stays.
- Decoding: percent escapes are UTF-8. A `%` not followed by two ASCII hex digits stays as it is (other scripts' digits do not count as hex). In query values a `+` is a space, as Android's `Uri.getQueryParameter` and PHP `urlencode` treat it; a real plus is `%2B`. In the label a `+` stays a plus. Bytes that are not valid UTF-8, or a lone surrogate in the text, reject the whole URI (`BadEncoding`). This holds for every parameter, also for unknown ones.
- `build` writes a space as `%20` and a plus as `%2B`, writes the issuer both as the label prefix and as the `issuer` parameter, and writes the secret without padding. An account without an issuer whose name contains a colon gets a leading `:`, so the name survives `parse`. One loss: an account name that starts with a space, behind an issuer (or containing a colon), comes back from `build` then `parse` without those spaces. `build` does not check the name: an account with an empty name builds a URI that `parse` rejects.

`OtpAuthException.reason` is one of: `NotOtpAuth` (not an `otpauth://` URI), `UnknownType`, `MissingSecret`, `BadSecret` (not Base32, or empty after decoding), `BadDigits`, `BadPeriod`, `MissingCounter`, `BadCounter`, `BadAlgorithm`, `MissingLabel` (empty account name), `BadEncoding` (invalid UTF-8 or a lone surrogate). The message holds only the reason, never the URI or the secret. The app shows `BadEncoding` with the same text as `NotOtpAuth` ("This is not an authenticator code.") and `MissingLabel` as "The code has no account name."

`Base32.decode` rules:

- The RFC 4648 alphabet, in any case. Spaces and `-` are skipped anywhere.
- `=` is allowed only after the last data character. A data character after a `=` is rejected. The number of `=` is not checked.
- A final group of 1, 3 or 6 characters is rejected, because no whole number of bytes ends there. Other lengths are accepted with or without padding.
- Non-zero bits left over in the last character are accepted, because real issuers write them.
- Errors are `IllegalArgumentException`; `parse` turns them into `BadSecret`.

## Vault blob (on the device)

Seeds are encrypted under a random 32-byte data key. The blob is stored in the DataStore file `vault`:

    "RMFAV1" (6 ASCII bytes) | nonce (12 bytes) | AES-256-GCM ciphertext | tag (16 bytes)

The associated data is the six magic bytes. The plaintext is the account JSON. A new random nonce is used on every save. A blob shorter than 6 + 12 + 16 bytes, with another magic, with a failing tag or with invalid JSON raises `VaultCorruptException`. A damaged DataStore file raises it too: the store's corruption handler replaces the file by preferences that hold only a marker key (not empty preferences, which would read as "nothing stored" and let a first run overwrite the vault silently), and `DataStoreBlobStore.read()` throws `VaultCorruptException` while the marker is there or when the stored value is not base64. `clear()` and `write()` remove the marker, so `reset()` works. A damaged `vault_key` file means the wrapped key cannot be read back: `KeystoreKeyWrapper.hasKey()` is false and `unwrap()` throws `VaultKeyLostException`.

The data key is wrapped by the Keystore key (alias `rostdav_mfa_vault_key`) and stored in the DataStore file `vault_key` as:

    iv (12 bytes) | AES-256-GCM ciphertext of the data key | tag (16 bytes)

The Keystore key is AES-256, GCM, no padding, StrongBox when the device has it (otherwise the normal Keystore; a StrongBox attempt that fails with `StrongBoxUnavailableException`, `ProviderException` or another `GeneralSecurityException` falls back to it), `setUserAuthenticationRequired(true)` with a window of 10 seconds. On API 30 and higher the window accepts `BIOMETRIC_STRONG` or `DEVICE_CREDENTIAL`; below 30 a positive validity duration allows a biometric or the credential. `setInvalidatedByBiometricEnrollment(false)`. The backup rules exclude the DataStore files, so the vault is never part of an Android backup.

## Backup file

A UTF-8 JSON object:

    {"app":"rostdav-mfa","v":1,"kdf":{"alg":"argon2id","m":65536,"t":3,"p":1,"salt":"<base64, 16 bytes>"},"enc":{"alg":"aes-256-gcm","nonce":"<base64, 12 bytes>"},"data":"<base64>"}

- Key: Argon2id version 0x13, 32-byte output, parameters from the header. Export writes memory 65536 KiB, 3 iterations, parallelism 1. The passphrase is NFKC-normalised and encoded as UTF-8.
- `data` is the AES-256-GCM ciphertext with the 16-byte tag at its end, over the account JSON.
- The associated data is the header object `{"app":...,"v":...,"kdf":{...},"enc":{...}}` (members in that order, no whitespace, `data` left out) as UTF-8. It is always rebuilt from the parsed values, so export and import use the same bytes.
- Base64 is the standard alphabet with padding.
- Limits on import, checked before anything is derived: `v` is 1; `kdf.alg` is `argon2id`; `enc.alg` is `aes-256-gcm`; `p` 1 to 4; `m` from 8 times `p` up to 131072 KiB; `t` 1 to 10; salt 16 bytes; nonce 12 bytes. Anything else is a `BackupFormatException`.
- Argon2 allocates all its memory up front: export and import allocate up to 136 MiB and block for seconds, so the UI must run them off the main thread. If the allocation fails, the `OutOfMemoryError` becomes a `BackupFormatException` with the message `not enough memory for the backup key derivation`.
- Export needs a passphrase of at least 8 characters (code points, after normalisation); import does not check the length.
- A wrong passphrase and a damaged file both give `BackupDecryptException`, since they cannot be told apart. Valid decryption with unusable contents gives `BackupFormatException`.
- The parser is strict: a member it does not know (at the top level, in `kdf` or in `enc`), a member of the wrong JSON type, base64 whose length is not a multiple of 4 (unpadded), and `data` shorter than the 16-byte tag are each a `BackupFormatException`, raised before the key derivation runs. A passphrase that cannot be encoded as UTF-8 (a lone surrogate) is a `BackupFormatException` too.
- Import into a session skips accounts that equal an existing one (issuer, label, algorithm, digits, period and secret) and gives new ids to the rest. The type and the HOTP counter are not compared. The check also runs against accounts added earlier in the same import, so a file that holds the same account twice adds it once. The result is an `ImportResult(added, skipped)`. When nothing is added, nothing is saved.

## Unlock and session rules

- `VaultRepository.unlock()` returns at once if the session is unlocked. Otherwise it calls the authenticator (the prompt, which opens the Keystore window for 10 seconds) and then `VaultSession.open()`, which calls `EncryptedSeedStore.load()`. `unlock()` and `reset()` share a mutex: a second `unlock()` that waited behind the first finds the session open and does not prompt, and a `reset()` never runs between an unlock's load and its install (that would leave the session open under a key reset had destroyed). `reset()` does not wait behind an unlock whose prompt is showing: it first cancels the unlock that holds the mutex (the prompt closes and that unlock ends with a `CancellationException`), then takes the mutex. A load that is already running still finishes before reset goes on. `lock()` does not take the mutex.
- `BiometricUnlocker.authenticate()` switches to the main thread itself. When the prompt fails because biometrics are locked out (`ERROR_LOCKOUT` or `ERROR_LOCKOUT_PERMANENT`), it throws `VaultAuthRequiredException` with `lockedOut = true`. The app then says "Too many attempts. Unlock the phone with your PIN, pattern or password, or try again later." on every unlock, also a plain Unlock tap (not only before a save), and on the Backup and Restore screens.
- Loop guard. On API 28 and below the Keystore can refuse the key right after a fingerprint the prompt accepted, so the prompt would come back for ever. `VaultRepository.unlock()` counts the `VaultAuthRequiredException`s that `session.open()` throws after the prompt succeeded, in a row. The first is passed on as it is (treated like a cancel). The second is thrown with `afterPrompt = true`, and the app says "The vault could not be opened after you confirmed. Try again." On API 28 and below the third is thrown as `VaultKeyLostException` (with the auth failure as its cause), so the vault moves to "The vault cannot be opened", and that card tells the user to close and reopen the app before starting a new vault. On API 29 and above a failure after a prompt is a passing Keystore glitch and never ends the vault: every further one stays `afterPrompt`. A cancelled or failed prompt does not count; a successful unlock and `reset()` set the count back to 0. The count lives in memory only, under the unlock mutex. A lockout wins over `afterPrompt` when both are set.
- A `VaultLockedException` from the unlock (a lock that raced it) counts as a cancelled prompt: before a save it shows "Unlock to save", otherwise nothing.
- `EncryptedSeedStore.load()` calls are serialised by a private mutex, so two first-run loads on one store never both create a key. `lock()` and `reset()` do not take it and never wait for a load; a load in flight when they run fails with `VaultLockedException`.
- `load()` on a first run (no blob, no wrapped key) makes a random data key and wraps it at once, while the window is open, and returns an empty list. With a wrapped key it unwraps it and decrypts the blob. A wrapped key without a blob opens an empty vault under that key. A blob without a key raises `VaultKeyLostException`. A failed first-run wrap destroys the key again.
- Every `load()` first zeroes and drops the data key an earlier load installed. So a failed load (for example `VaultAuthRequiredException` after an earlier successful unlock) leaves the store locked, and a `save` then fails with `VaultLockedException`.
- A first-run load that races `reset()` can leave a wrapped key without a blob. That is harmless: the next `load()` opens an empty vault under that key.
- A closed window gives `VaultAuthRequiredException`. A key that the Keystore invalidated (`KeyPermanentlyInvalidatedException`, or on keystore2 an `UnrecoverableKeyException` from `getKey`, anywhere in the cause chain), or a wrapped key that fails its tag, gives `VaultKeyLostException`. On API 28 and lower the Keystore can report a closed window as `IllegalBlockSizeException`, so there that also gives `VaultAuthRequiredException`; a real key failure on API 28 then looks the same and asks for authentication again. On API 33 and higher a failure the Keystore marks as transient is passed on unchanged, not reported as a lost key.
- Auto-lock: `appLeft()` stores `SystemClock.elapsedRealtime()` when the session is unlocked and no time is stored yet, so a second `appLeft()` does not move the start of the window. `appReturned()` locks the session if at least 60 000 ms passed since then, and does nothing if the app was not left. The clock is monotonic, so changing the wall clock does not keep the vault open.
- `lock()` zeroes the in-memory accounts and the data key. A mutation (add, update, remove, import, next HOTP) saves first and commits to memory only if the save succeeded and `lock()` did not run meanwhile; otherwise it throws `VaultLockedException`. Mutations are serialised by a mutex. If `lock()` runs while a save is in flight, the mutation throws `VaultLockedException` even when the save finished: the change is then on disk, the session stays locked, and the next unlock shows the change. `open()` also invalidates mutations in flight, so a mutation cannot replace a list that was opened again meanwhile. A mutation with an unknown id throws `NoSuchElementException`; a failed save leaves the previous list and its secrets in place.
- The session copies secrets in and out and zeroes its own arrays on lock. It also zeroes the list `load()` returned once it has copied it, and the copies it handed to `save()` once the call returns, so a `SeedStore` must copy what it keeps. A failed `open()` on a locked session leaves it locked.
- `reset()` (`VaultRepository.reset()`, `VaultSession.reset()`, `SeedStore.reset()`) deletes the stored blob and the wrapped Keystore key and zeroes the in-memory key. It works from the locked state and after a failed load (key lost, corrupt blob, authentication required). The session locks its own state and then calls `SeedStore.reset()`, which locks the store once; it takes no mutation lock, so a mutation in flight or queued fails with `VaultLockedException` and reset is never stuck behind a whole mutation. The store orders blob writes against the clear with a private mutex: a write that is already inside the blob store completes before `clear()` runs, and a save that has not started writing re-checks the lock generation and does not write. So after `reset()` returns, no old blob can reappear. If deleting the blob or the key fails, the other is still attempted and the first failure is rethrown with the second suppressed. After `reset()` the session is locked; the next `unlock()` authenticates (opening the Keystore window, which creating the new wrapped key needs) and opens an empty vault. Both a restore and a new vault go through this.
- `code(id, epochSeconds)` is for TOTP accounts, `nextHotp(id)` saves the incremented counter before it returns the code.

## Accepted risks

1. A new fingerprint does not invalidate the key (`setInvalidatedByBiometricEnrollment(false)`, chosen so that adding a finger does not destroy the vault). Someone who knows the device PIN can therefore enrol a fingerprint of their own and unlock the vault with it. The PIN alone already unlocks the vault through the device credential, so the vault is no stronger than the device lock.
2. Removing the lock screen (or resetting it) makes Android delete Keystore keys that need authentication. The wrapped data key is then useless and the vault is lost. `load()` reports this as `VaultKeyLostException`. The only recovery is a backup.
3. The backup passphrase is NFKC-normalised through `java.text.Normalizer`, which takes and returns a `String`. A `String` cannot be zeroed, so the normalised passphrase stays in memory until the garbage collector reuses it. This is a platform limit and will not be fixed. The `CharArray` the screens hand over, and the UTF-8 bytes made from the normalised text, are zeroed.

## Checks done and not done

Unit tests cover the JVM module (including the RFC vectors, the zeroing, the lock races and the backup limits) and the Android parts that need no prompt. Instrumented tests on the emulator cover the Keystore wrapper.

Manual unlock check (emulator-5554, API 35, device PIN set): a throwaway instrumented test started `MainActivity`, called `BiometricUnlocker.authenticate()` and the PIN was typed with `input text`. Creating the key before authentication raised `VaultAuthRequiredException`. After the prompt succeeded, `KeystoreKeyWrapper.create` and `unwrap` worked at once (32 bytes back), and `unwrap` 15 seconds after the start of the window raised `VaultAuthRequiredException`. That test was deleted. It ran on the unlocker and the wrapper, not on the `AppContainer` wiring; the screens and their by-hand checks are in "The screens" below.

Not verified: API 28 and 29 (the `setUserAuthenticationValidityDurationSeconds` and `setDeviceCredentialAllowed` branches), a real fingerprint sensor, StrongBox hardware, and a physical phone. The emulator has no StrongBox, so the fallback to the normal Keystore is what ran.

## Release build

`./gradlew :app:assembleNopushRelease` builds with R8 and reports no missing class for Bouncy Castle, so `app/proguard-rules.pro` needs no rule for it. Measured on 2026-12-03 (bcprov 1.87, signing config absent, output `app-nopush-release-unsigned.apk`, 5,996,181 bytes): R8 renames the classes it keeps, so `apkanalyzer dex packages --defined-only <apk> | grep org.bouncycastle` finds nothing. The R8 mapping (`app/build/outputs/mapping/nopushRelease/mapping.txt`) lists 21 Bouncy Castle classes, and all 21 are in the dex under their new names, 10,932 bytes of dex in total:

- `org.bouncycastle.crypto`: `CryptoServicesConstraints`, `CryptoServicesPermission`, `CryptoServicesRegistrar` and `CryptoServicesRegistrar$1`.
- `org.bouncycastle.crypto.constraints`: `ConstraintUtils`, `QuantumVulnerableConstraint`, `ServicesConstraint`.
- `org.bouncycastle.crypto.digests`: `Blake2bDigest`.
- `org.bouncycastle.crypto.generators`: `Argon2BytesGenerator` and its inner classes `Block`, `FixedBlockPool`, `Position`.
- `org.bouncycastle.crypto.params`: `DHParameters`, `DSAParameters`, `DSAValidationParameters`.
- `org.bouncycastle.util`: `Properties`, `Properties$1`, `Strings`, `Strings$1`.
- `org.bouncycastle.util.encoders`: `DecoderException`, `Hex`.

So R8 keeps the Argon2 generator, the Blake2b digest it uses, and the registrar and utility classes they reach; the rest of bcprov is removed. The shrunken APK was not run on a device.

## The screens

The vault UI lives in `app.rustmfa.android.ui.vault` (the composables) and `app.rustmfa.android.vault` (`VaultViewModel`, `BackupViewModel`, `RestoreFlow`, the clipboard, the prefs and the file access). The design is in `docs/superpowers/specs/2026-11-15-vault-ui-design.md`.

- **Accounts section on the Overview.** One card per state: no vault yet ("Add your first account"), locked ("Unlock"), empty, the account list, and "The vault cannot be opened". A TOTP row shows the code in two groups and a countdown ring (danger colour in the last 5 seconds); a HOTP row shows "Tap to generate" and then the code with a refresh button. One ticker updates the codes every second while the app is in the foreground and the vault is open, on any screen (not only the Overview, as the design first said); the owner chose to keep it that way. It stops when the app is left. "Lock now" locks at once.
- **A long code at large text.** When the code does not fit beside the names (measured, not a font-scale threshold; the names keep at least 72 dp), the row puts the code under the names. So an 8-digit code at 360 dp and twice the font size shows whole.
- **TalkBack.** A row reads its names (and, for TOTP, the seconds left), never the code digits. Its click label is "Copy" ("Generate code" on a HOTP row without a code). The custom actions Edit and Delete open their dialogs directly; a HOTP row with a code also offers "Next code".
- **Copy.** A tap copies the code as a sensitive clip (hidden from the clipboard preview on Android 13 and newer). The app clears the clip 30 seconds after the last copy if it is still its own. A new copy cancels the clear the earlier copy scheduled, so only the latest clip is cleared, 30 seconds after it was made. From the background, Android 10 and newer do not let the app read the clipboard, so the clip may stay; this is best effort. The app does not clear the clipboard unconditionally, because that could wipe something the user copied later.
- **Long-press sheet.** Copy, Edit (service and account name only, both trimmed; the account name is required; the secret and settings of a saved account cannot be changed) and Delete (asks first). The sheet and its dialogs close when the row goes away or the vault locks. If the vault locked meanwhile, saving asks for the fingerprint or PIN once more; a cancelled prompt shows "Unlock to save". If the key turns out lost or the vault corrupt while saving, the app says "The vault cannot be opened. Go back to the overview to restore it." and the Overview shows the "cannot be opened" card.
- **Add account.** The `+` unlocks first (the first unlock creates the vault). The unlock runs in `VaultViewModel.requestAdd()`, so a rotation while the prompt is open does not lose it: the Add screen opens once the vault is open (`openAdd`), and a second tap shows no second prompt. Three choices: Scan QR code (an `otpauth://` URI, then the Check the account screen with the names, the settings and the first code), Enter by hand (secret as dots with a show toggle, TOTP or HOTP, Advanced for algorithm, digits, period or counter), and Import a backup. Import replaces Add on the back stack, so Back from it returns to the Overview. The account name is required on Check the account and Enter by hand; the service is optional. A second tap on Add while the first save runs does nothing; the button works again after a save that did not add (a duplicate, a cancelled prompt, a failure). A wrong period or counter opens Advanced, so its error shows. The Name error shows once the name field was touched or a secret was typed, so an empty form shows none, also after the activity was recreated. An account that is already there is skipped with "This account is already in the vault". `addAccount` zeroes the secret of the account it was given once the save is done (the screens pass their own copy).
- **Backup.** From the Settings row "Backup" (subtitle "Last backup: date" or "No backup yet") or the "No backup yet" banner on the Overview (Later hides it for 7 days). The screen first says that removing the screen lock deletes the vault. Create: a passphrase twice (at least 8 characters), then the system file picker, which suggests `rostdav-mfa-backup-<date>.json` (the date from the view model's clock, in UTC); the key derivation runs off the main thread behind a progress indicator. Restore: pick a file, type its passphrase; the accounts are added and existing ones skipped ("Added 2, skipped 0").
- **The vault cannot be opened.** On `VaultKeyLostException` or `VaultCorruptException` the card offers "Restore from a backup" and "Start a new vault". Restore decrypts the file first, asks "This replaces the unreadable vault", then resets and unlocks; if that unlock is cancelled, the screen offers "Finish restoring". Only Cancel on that question drops the decrypted list: a tap outside the dialog keeps it, and Back does nothing while it shows (deliberate; Cancel is always there). If the process died after the reset, the decrypted list is gone; the Restore screen then says "The unreadable vault is already deleted. Choose the backup file again to restore it." instead of the usual text. Start a new vault asks first and then resets. `startNewVault()` and `restoreConfirm()` do nothing unless the state is "cannot be opened" (NeedsReset), so no reset can run from another state.
- **The vault check.** Every refresh first checks whether a vault is stored, then reads whether the session is open, so an unlock that finished during the check wins. A check that fails shows Locked (never NoVault, never "cannot be opened"), so an I/O hiccup does not offer a reset; a failed check while "cannot be opened" already shows keeps that card.
- **Screen capture.** `FLAG_SECURE` is set only where a code or a secret shows. The Home destination (the Overview with the account list) holds it while the vault is open (unlocked or empty); Settings, Devices and Requests do not, even while the vault is open. The scan, by-hand, Check the account, backup, restore and Approve screens hold it whatever the state, and so do the onboarding scan and the onboarding token entry (they show the enrollment token). The Add choice screen (three option rows, no secret) does not hold it. Holders are counted per window (`SecureWhile`), so two screens do not clear each other's flag. The account action sheet is a window of its own, which the activity's flag does not cover.
- **Auto-lock.** `MainActivity` calls `appLeft()` in `onStop` and `appReturned()` in `onStart`; 60 seconds away locks the vault, a rotation does not.

Not built (non-goals of this version): search, sorting or folders, service logos (the letter tile stays), editing the secret or settings of a saved account, import formats of other authenticator apps, tablet layouts and widgets.

### Obligations from the core reviews

All six obligations the core reviews listed for the UI are met:

- `BiometricUnlocker` runs on the main thread: `MainActivity`'s authenticator switches to `Dispatchers.Main`.
- The authenticator is set in `onStart` and set back to `AppContainer.NO_AUTHENTICATOR` in `onStop` (only if it is still this activity's, so a restarted activity keeps its own). The Activity does not leak.
- All unlocks and resets go through `VaultRepository` (via `VaultViewModel`), never `VaultSession.open()` or `reset()` directly. Reset is offered only from the "cannot be opened" card, after the failed unlock's prompt has finished.
- `appLeft()` and `appReturned()` are called from `MainActivity`'s lifecycle. `MainActivityLifecycleTest` checks only the authenticator (set in `onStart`, set back in `onStop`); the 60-second auto-lock and its 59 999 / 60 000 ms boundary are JVM tests (`VaultViewModelTest`, `VaultRepositoryTest`, `VaultSessionTest`).
- Users are nudged to make a backup: the Overview banner, the Settings subtitle and the note on the Backup screen.
- `VaultKeyLostException` and `VaultCorruptException` lead to the restore or new-vault flow, both confirmed first; the backup is decrypted before `reset()`, so a wrong passphrase costs nothing. `VaultAuthRequiredException` is treated as a cancelled prompt and not reported as an error.

Remaining, known and accepted for now (from the task reviews): cancelling the unlock or a failed write after the save picker can leave an empty or partial backup file; the clipboard clear in the background as above; the NFKC passphrase string (accepted risk 3). The release build with the screens has not been run on a device.

### Checks done for the screens

Instrumented tests (emulator-5554, API 35) cover the Accounts section, the sheet and dialogs, the add flow, the Backup and Restore screens, the `FLAG_SECURE` holders and the lifecycle; the JVM tests cover the view models, the form validation and the restore flow. By hand on the same emulator, against a test Rostdav: an account added by hand showed codes equal to an independent RFC 6238 calculation; a duplicate was refused; screencap was black while the vault was unlocked; a backup was saved to Downloads, the app data was cleared, and the backup was restored into a new vault (a wrong passphrase was refused first); after clearing and setting the screen lock again, the vault could not be opened, and "Restore from a backup" (with a cancelled prompt and "Finish restoring" on the way) brought the accounts back. The details are in `docs/e2e.md`.

Not verified: scanning a real QR code with the camera (the parsing is unit-tested), "Start a new vault" by hand (covered by JVM and dialog tests), API 28 and 29, StrongBox, a real fingerprint sensor, and a physical phone.
