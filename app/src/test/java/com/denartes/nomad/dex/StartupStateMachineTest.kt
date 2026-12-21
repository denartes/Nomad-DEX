package com.denartes.nomad.dex

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StartupStateMachineTest {
    @Test
    fun startupEvaluationCannotRestartAnActiveOperationOrSession() {
        assertTrue(StartupStateMachine.canEvaluateStartup(StartupStage.CONNECTING, false))
        assertFalse(StartupStateMachine.canEvaluateStartup(StartupStage.CONNECTING, true))
        assertFalse(StartupStateMachine.canEvaluateStartup(StartupStage.STARTING_PRIVILEGED_SERVICE, false))
        assertFalse(StartupStateMachine.canEvaluateStartup(StartupStage.STARTING_DESKTOP_STREAM, false))
        assertFalse(StartupStateMachine.canEvaluateStartup(StartupStage.RUNNING, false))
        assertFalse(StartupStateMachine.canEvaluateStartup(StartupStage.STOPPING, false))
        assertFalse(StartupStateMachine.canEvaluateStartup(StartupStage.FAILED, false))
        assertTrue(StartupStateMachine.canEvaluateStartup(StartupStage.CHECKING_PREREQUISITES, false))
    }

    @Test
    fun pairingReplyIsAcceptedOnlyWhileAwaitingPairingOrAfterColdStart() {
        val allowed = setOf(
            StartupStage.IDLE,
            StartupStage.WAITING_FOR_PAIRING_SERVICE,
            StartupStage.WAITING_FOR_PAIRING_CODE
        )
        StartupStage.values().forEach { stage ->
            assertEquals(stage in allowed, StartupStateMachine.canAcceptPairingCode(stage))
        }
    }

    @Test
    fun pairingCodeNotificationAlertsOnlyWhenPairingServiceBecomesAvailable() {
        assertEquals(
            true,
            StartupStateMachine.shouldAlertPairingCodeNotification(
                StartupStage.WAITING_FOR_PAIRING_SERVICE,
                StartupStage.WAITING_FOR_PAIRING_CODE
            )
        )
        assertEquals(
            false,
            StartupStateMachine.shouldAlertPairingCodeNotification(
                StartupStage.WAITING_FOR_PAIRING_CODE,
                StartupStage.WAITING_FOR_PAIRING_CODE
            )
        )
        assertEquals(
            false,
            StartupStateMachine.shouldAlertPairingCodeNotification(
                StartupStage.PAIRING,
                StartupStage.CONNECTING
            )
        )
    }

    @Test
    fun everyEventHasAnExplicitDestinationStage() {
        val expected = mapOf(
            StartupEvent.START to StartupStage.CHECKING_PREREQUISITES,
            StartupEvent.RETRY to StartupStage.CHECKING_PREREQUISITES,
            StartupEvent.LOCAL_NETWORK_PERMISSION_REQUIRED to StartupStage.WAITING_FOR_LOCAL_NETWORK_PERMISSION,
            StartupEvent.LOCAL_NETWORK_PERMISSION_GRANTED to StartupStage.CHECKING_PREREQUISITES,
            StartupEvent.NOTIFICATION_PERMISSION_REQUIRED to StartupStage.WAITING_FOR_NOTIFICATION_PERMISSION,
            StartupEvent.NOTIFICATION_PERMISSION_GRANTED to StartupStage.CHECKING_PREREQUISITES,
            StartupEvent.WIRELESS_DEBUGGING_DISABLED to StartupStage.WAITING_FOR_WIRELESS_DEBUGGING,
            StartupEvent.WIRELESS_DEBUGGING_ENABLED to StartupStage.CHECKING_PREREQUISITES,
            StartupEvent.PAIRING_REQUIRED to StartupStage.WAITING_FOR_PAIRING_SERVICE,
            StartupEvent.PAIRING_SERVICE_FOUND to StartupStage.WAITING_FOR_PAIRING_CODE,
            StartupEvent.PAIRING_CODE_SUBMITTED to StartupStage.PAIRING,
            StartupEvent.PAIRING_SUCCEEDED to StartupStage.CONNECTING,
            StartupEvent.PAIRING_FAILED to StartupStage.FAILED,
            StartupEvent.CONNECTING_STARTED to StartupStage.CONNECTING,
            StartupEvent.SHELL_CONNECTED to StartupStage.STARTING_PRIVILEGED_SERVICE,
            StartupEvent.CONNECTION_SUCCEEDED to StartupStage.CONNECTING,
            StartupEvent.CONNECTION_FAILED to StartupStage.FAILED,
            StartupEvent.CONNECTION_LOST to StartupStage.CONNECTING,
            StartupEvent.SERVICE_STARTING to StartupStage.STARTING_PRIVILEGED_SERVICE,
            StartupEvent.SERVICE_STARTED to StartupStage.STARTING_DESKTOP_STREAM,
            StartupEvent.STREAM_STARTED to StartupStage.STARTING_DESKTOP_STREAM,
            StartupEvent.SESSION_STARTED to StartupStage.RUNNING,
            StartupEvent.STOP_REQUESTED to StartupStage.STOPPING,
            StartupEvent.STOP_SUCCEEDED to StartupStage.IDLE,
            StartupEvent.FAILURE to StartupStage.FAILED
        )

        assertEquals(StartupEvent.values().toSet(), expected.keys)
        expected.forEach { (event, stage) ->
            assertEquals(stage, StartupStateMachine.transition(StartupState(), event).stage)
        }
    }

    @Test
    fun firstUseMovesFromStartThroughWirelessAndPairingToRunning() {
        var state = StartupStateMachine.transition(StartupState(), StartupEvent.START)
        assertEquals(StartupStage.CHECKING_PREREQUISITES, state.stage)

        state = StartupStateMachine.transition(state, StartupEvent.WIRELESS_DEBUGGING_DISABLED)
        assertEquals(StartupStage.WAITING_FOR_WIRELESS_DEBUGGING, state.stage)

        state = StartupStateMachine.transition(state, StartupEvent.WIRELESS_DEBUGGING_ENABLED)
        state = StartupStateMachine.transition(state, StartupEvent.PAIRING_REQUIRED)
        assertEquals(StartupStage.WAITING_FOR_PAIRING_SERVICE, state.stage)

        state = StartupStateMachine.transition(state, StartupEvent.PAIRING_SERVICE_FOUND)
        state = StartupStateMachine.transition(state, StartupEvent.PAIRING_CODE_SUBMITTED)
        state = StartupStateMachine.transition(state, StartupEvent.PAIRING_SUCCEEDED)
        state = StartupStateMachine.transition(state, StartupEvent.CONNECTION_SUCCEEDED)
        state = StartupStateMachine.transition(state, StartupEvent.SHELL_CONNECTED)
        assertEquals(StartupStage.STARTING_PRIVILEGED_SERVICE, state.stage)

        state = StartupStateMachine.transition(state, StartupEvent.SERVICE_STARTING)
        state = StartupStateMachine.transition(state, StartupEvent.SERVICE_STARTED)
        assertEquals(StartupStage.STARTING_DESKTOP_STREAM, state.stage)
        state = StartupStateMachine.transition(state, StartupEvent.STREAM_STARTED)
        state = StartupStateMachine.transition(state, StartupEvent.SESSION_STARTED)
        assertEquals(StartupStage.RUNNING, state.stage)
    }

    @Test
    fun permissionAndExpiredPairingFailuresCanResume() {
        var state = StartupStateMachine.transition(StartupState(), StartupEvent.START)
        state = StartupStateMachine.transition(state, StartupEvent.LOCAL_NETWORK_PERMISSION_REQUIRED)
        assertEquals(StartupStage.WAITING_FOR_LOCAL_NETWORK_PERMISSION, state.stage)
        state = StartupStateMachine.transition(state, StartupEvent.LOCAL_NETWORK_PERMISSION_GRANTED)
        state = StartupStateMachine.transition(state, StartupEvent.NOTIFICATION_PERMISSION_REQUIRED)
        assertEquals(StartupStage.WAITING_FOR_NOTIFICATION_PERMISSION, state.stage)
        state = StartupStateMachine.transition(state, StartupEvent.NOTIFICATION_PERMISSION_GRANTED)
        state = StartupStateMachine.transition(state, StartupEvent.PAIRING_REQUIRED)
        state = StartupStateMachine.transition(state, StartupEvent.PAIRING_SERVICE_FOUND)
        state = StartupStateMachine.transition(state, StartupEvent.PAIRING_CODE_SUBMITTED)
        state = StartupStateMachine.transition(state, StartupEvent.PAIRING_FAILED)

        assertEquals(StartupStage.FAILED, state.stage)
        assertEquals(StartupStage.PAIRING, state.failedStage)
        assertEquals(StartupStage.CHECKING_PREREQUISITES,
            StartupStateMachine.transition(state, StartupEvent.RETRY).stage)
    }

    @Test
    fun connectionFailureWaitsForExplicitRetryAndStopReturnsToIdle() {
        var state = StartupStateMachine.transition(StartupState(), StartupEvent.START)
        state = StartupStateMachine.transition(state, StartupEvent.PAIRING_REQUIRED)
        state = StartupStateMachine.transition(state, StartupEvent.PAIRING_SERVICE_FOUND)
        state = StartupStateMachine.transition(state, StartupEvent.PAIRING_CODE_SUBMITTED)
        state = StartupStateMachine.transition(state, StartupEvent.PAIRING_SUCCEEDED)
        state = StartupStateMachine.transition(state, StartupEvent.CONNECTION_FAILED)
        assertEquals(StartupStage.FAILED, state.stage)
        assertEquals(StartupStage.CONNECTING, state.failedStage)

        state = StartupStateMachine.transition(state, StartupEvent.RETRY)
        state = StartupStateMachine.transition(state, StartupEvent.STOP_REQUESTED)
        assertEquals(StartupStage.STOPPING, state.stage)
        state = StartupStateMachine.transition(state, StartupEvent.STOP_SUCCEEDED)
        assertEquals(StartupStage.IDLE, state.stage)
    }

    @Test
    fun genericFailureRetainsTheFailedStageForRecoveryGuidance() {
        val state = StartupState(StartupStage.STARTING_DESKTOP_STREAM)
        val failed = StartupStateMachine.transition(state, StartupEvent.FAILURE)

        assertEquals(StartupStage.FAILED, failed.stage)
        assertEquals(StartupStage.STARTING_DESKTOP_STREAM, failed.failedStage)
        assertEquals(
            "Startup failed during starting desktop stream.",
            StartupStateMachine.progressMessage(failed)
        )
    }
}
