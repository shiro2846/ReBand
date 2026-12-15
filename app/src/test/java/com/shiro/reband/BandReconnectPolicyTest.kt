package com.shiro.reband

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BandReconnectPolicyTest {

    @Test
    fun forceRestartAlwaysResetsStuckOrZombieSessions() {
        assertEquals(
            ConnectDecision.RESET_AND_START,
            decideConnectAction(
                state = BandConnectionState.CONNECTING,
                isConnected = false,
                isRfcommConnected = false,
                connectionInProgress = true,
                attemptAgeMs = 1_000L,
                forceRestart = true
            )
        )
        assertEquals(
            ConnectDecision.RESET_AND_START,
            decideConnectAction(
                state = BandConnectionState.READY,
                isConnected = true,
                isRfcommConnected = true,
                connectionInProgress = false,
                attemptAgeMs = 0L,
                forceRestart = true
            )
        )
    }

    @Test
    fun staleConnectingOrHandshakingAttemptAutoResetsInsteadOfDeadlocking() {
        assertEquals(
            ConnectDecision.IGNORE_IN_PROGRESS,
            decideConnectAction(
                state = BandConnectionState.CONNECTING,
                isConnected = false,
                isRfcommConnected = false,
                connectionInProgress = true,
                attemptAgeMs = 5_000L,
                forceRestart = false
            )
        )
        assertEquals(
            ConnectDecision.RESET_AND_START,
            decideConnectAction(
                state = BandConnectionState.CONNECTING,
                isConnected = false,
                isRfcommConnected = false,
                connectionInProgress = false, // Simulates premature flag clear while state stayed CONNECTING
                attemptAgeMs = CONNECT_ATTEMPT_STALE_MS,
                forceRestart = false
            )
        )
        assertEquals(
            ConnectDecision.RESET_AND_START,
            decideConnectAction(
                state = BandConnectionState.HANDSHAKING,
                isConnected = false,
                isRfcommConnected = false,
                connectionInProgress = true,
                attemptAgeMs = CONNECT_ATTEMPT_STALE_MS + 1L,
                forceRestart = false
            )
        )
    }

    @Test
    fun degradedGattOnlyStateResetsForRfcommRecovery() {
        assertEquals(
            ConnectDecision.RESET_AND_START,
            decideConnectAction(
                state = BandConnectionState.DEGRADED,
                isConnected = true,
                isRfcommConnected = false,
                connectionInProgress = false,
                attemptAgeMs = 0L,
                forceRestart = false
            )
        )
    }

    @Test
    fun readyRfcommConnectionIgnoresAutoReconnect() {
        assertEquals(
            ConnectDecision.IGNORE_ALREADY_READY,
            decideConnectAction(
                state = BandConnectionState.READY,
                isConnected = true,
                isRfcommConnected = true,
                connectionInProgress = false,
                attemptAgeMs = 0L,
                forceRestart = false
            )
        )
        assertEquals(
            ConnectDecision.START_FRESH,
            decideConnectAction(
                state = BandConnectionState.DISCONNECTED,
                isConnected = false,
                isRfcommConnected = false,
                connectionInProgress = false,
                attemptAgeMs = Long.MAX_VALUE,
                forceRestart = false
            )
        )
    }

    @Test
    fun bondedBandNeverFallsBackToZombieBleGatt() {
        assertFalse(shouldFallbackToBleGatt(isBonded = true))
        assertTrue(shouldFallbackToBleGatt(isBonded = false))
    }

    @Test
    fun rfcommCandidatesExcludeGenericSppAndStartWithPrimaryCargoUuid() {
        val candidates = rfcommConnectCandidates()
        assertEquals(
            RfcommConnectCandidate(BandUUIDs.CARGO_BLUETOOTH_PROTOCOL, secure = true),
            candidates.first()
        )
        assertFalse(candidates.any { it.uuid == BandUUIDs.STANDARD_SPP })
        assertTrue(candidates.size <= 3)
    }
}
