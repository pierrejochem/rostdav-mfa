package app.rustmfa.android.ui

import app.rustmfa.android.domain.ChallengeState
import app.rustmfa.android.net.ChallengeDetails
import app.rustmfa.android.net.ChallengeStatus
import kotlin.test.Test
import kotlin.test.assertEquals

class ApproveScreenStateTest {
    private val pending = ChallengeState.Pending(
        ChallengeDetails(
            challengeId = "ch_1", serviceName = "Rostdav", loginDevice = "Firefox", createdAt = "2026-11-14T11:59:30Z",
            expiresAt = "2026-11-14T12:00:30Z", status = ChallengeStatus.Pending, candidateNumbers = listOf(12, 47, 83),
            nonce = "n0nce", loginId = "login_1", audience = "rostdav", approximateLocation = null,
        ),
        30,
    )

    @Test fun `approved stays approved when revoked`() {
        assertEquals(ChallengeState.Approved, shownState(ChallengeState.Approved, revoked = true))
    }

    @Test fun `revoked wins over pending`() {
        assertEquals(ChallengeState.DeviceRevoked, shownState(pending, revoked = true))
    }

    @Test fun `not revoked passes the state through`() {
        for (s in listOf(pending, ChallengeState.Signing(null), ChallengeState.Approved)) {
            assertEquals(s, shownState(s, revoked = false))
        }
    }
}
