package com.fire17.livecalltx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.fire17.livecalltx.call.*

class CallStateMachineTest {
    private val sm = CallStateMachine(startDebounceMs = 1_500, stopDebounceMs = 3_000)
    private fun ev(e: CallEvent, t: Long) = sm.onEvent(e, t)

    @Test fun incomingCellular_idleRingingOffhookIdle() {
        assertTrue(ev(CallEvent.Cellular(CellState.RINGING, "+972501234567"), 0).isEmpty())
        assertEquals(listOf(CallAction.Start(SourceKind.CELLULAR, "+972501234567")), ev(CallEvent.Cellular(CellState.OFFHOOK), 1_000))
        assertEquals(SourceKind.CELLULAR, sm.recording)
        assertEquals(listOf(CallAction.Stop(SourceKind.CELLULAR)), ev(CallEvent.Cellular(CellState.IDLE), 60_000))
        assertNull(sm.recording)
    }

    @Test fun outgoingCellular_labelledOutgoing() {
        assertEquals(listOf(CallAction.Start(SourceKind.CELLULAR, "outgoing")), ev(CallEvent.Cellular(CellState.OFFHOOK), 0))
    }

    @Test fun missedCall_ringingThenIdle_recordsNothing() {
        ev(CallEvent.Cellular(CellState.RINGING, "123"), 0)
        assertTrue(ev(CallEvent.Cellular(CellState.IDLE), 20_000).isEmpty())
        assertNull(sm.recording)
        // number is forgotten: the next outgoing call is not mislabelled
        assertEquals(listOf(CallAction.Start(SourceKind.CELLULAR, "outgoing")), ev(CallEvent.Cellular(CellState.OFFHOOK), 30_000))
    }

    @Test fun duplicateOffhook_startsOnce() {
        ev(CallEvent.Cellular(CellState.OFFHOOK), 0)
        assertTrue(ev(CallEvent.Cellular(CellState.OFFHOOK), 100).isEmpty())
    }

    @Test fun voip_startsOnlyAfterDebounce_withWhatsappLabel() {
        ev(CallEvent.VoipHint("com.whatsapp"), 0)
        assertTrue(ev(CallEvent.AudioMode(true), 1_000).isEmpty())
        assertTrue(ev(CallEvent.Tick, 2_000).isEmpty())          // held 1.0 s < 1.5 s
        assertTrue(sm.needsTick)
        assertEquals(listOf(CallAction.Start(SourceKind.VOIP, "whatsapp")), ev(CallEvent.Tick, 2_600))
    }

    @Test fun voip_shortBlip_isIgnored() {
        ev(CallEvent.AudioMode(true), 0)
        ev(CallEvent.AudioMode(false), 800)
        assertTrue(ev(CallEvent.Tick, 5_000).isEmpty())
        assertNull(sm.recording)
    }

    @Test fun voip_modeFlicker_doesNotSplitRecording() {
        ev(CallEvent.AudioMode(true), 0)
        ev(CallEvent.Tick, 1_600)
        assertEquals(SourceKind.VOIP, sm.recording)
        assertTrue(ev(CallEvent.AudioMode(false), 10_000).isEmpty())
        assertTrue(ev(CallEvent.Tick, 11_000).isEmpty())
        assertTrue(ev(CallEvent.AudioMode(true), 12_000).isEmpty())   // back within 3 s: same recording
        assertTrue(ev(CallEvent.Tick, 20_000).isEmpty())
        assertEquals(SourceKind.VOIP, sm.recording)
    }

    @Test fun voip_stopsAfterStopDebounce() {
        ev(CallEvent.AudioMode(true), 0); ev(CallEvent.Tick, 1_500)
        ev(CallEvent.AudioMode(false), 30_000)
        assertTrue(ev(CallEvent.Tick, 32_999).isEmpty())
        assertEquals(listOf(CallAction.Stop(SourceKind.VOIP)), ev(CallEvent.Tick, 33_000))
        assertTrue(!sm.needsTick)
    }

    @Test fun voip_unknownOrStaleHint_labelledVoip() {
        ev(CallEvent.VoipHint("com.whatsapp"), 0)
        ev(CallEvent.AudioMode(true), 20 * 60_000L)
        assertEquals(listOf(CallAction.Start(SourceKind.VOIP, "voip")), ev(CallEvent.Tick, 20 * 60_000L + 2_000))
    }

    @Test fun cellularCall_suppressesVoipStart_andVoipModeDoesNotStopCellular() {
        ev(CallEvent.Cellular(CellState.OFFHOOK), 0)
        ev(CallEvent.AudioMode(true), 100)
        assertTrue(ev(CallEvent.Tick, 5_000).isEmpty())
        assertTrue(ev(CallEvent.AudioMode(false), 6_000).isEmpty())
        assertTrue(ev(CallEvent.Tick, 20_000).isEmpty())
        assertEquals(SourceKind.CELLULAR, sm.recording)
        assertEquals(listOf(CallAction.Stop(SourceKind.CELLULAR)), ev(CallEvent.Cellular(CellState.IDLE), 30_000))
    }

    @Test fun voipRecording_notStoppedByCellularIdle() {
        ev(CallEvent.AudioMode(true), 0); ev(CallEvent.Tick, 2_000)
        assertTrue(ev(CallEvent.Cellular(CellState.IDLE), 3_000).isEmpty())
        assertEquals(SourceKind.VOIP, sm.recording)
    }

    @Test fun autoRecordOff_recordsNothing_butManualWorks() {
        sm.autoRecord = false
        assertTrue(ev(CallEvent.Cellular(CellState.OFFHOOK), 0).isEmpty())
        ev(CallEvent.AudioMode(true), 0)
        assertTrue(ev(CallEvent.Tick, 10_000).isEmpty())
        assertEquals(listOf(CallAction.Start(SourceKind.MANUAL, "manual")), ev(CallEvent.ManualToggle, 11_000))
        assertEquals(listOf(CallAction.Stop(SourceKind.MANUAL)), ev(CallEvent.ManualToggle, 12_000))
    }

    @Test fun recorderFailure_noRetryStormWithinCall_retryOnNextCall() {
        ev(CallEvent.Cellular(CellState.OFFHOOK), 0)
        sm.recorderFailed()
        // the telephony callback and the PHONE_STATE receiver both report OFFHOOK: no second attempt
        assertTrue(ev(CallEvent.Cellular(CellState.OFFHOOK), 10).isEmpty())
        assertTrue(ev(CallEvent.Cellular(CellState.OFFHOOK), 20).isEmpty())
        ev(CallEvent.Cellular(CellState.IDLE), 1_000)
        assertEquals(1, ev(CallEvent.Cellular(CellState.OFFHOOK), 2_000).size)
    }

    @Test fun recorderFailure_voip_noRetryUntilModeEnds() {
        ev(CallEvent.AudioMode(true), 0)
        assertEquals(1, ev(CallEvent.Tick, 1_600).size)
        sm.recorderFailed()
        assertTrue(ev(CallEvent.Tick, 10_000).isEmpty())
        assertTrue(!sm.needsTick)
        ev(CallEvent.AudioMode(false), 20_000)
        ev(CallEvent.AudioMode(true), 30_000)
        assertEquals(1, ev(CallEvent.Tick, 31_600).size)
    }

    @Test fun lite_modeMap() {
        assertEquals(CellState.RINGING, ModeMap.cellOf(1))
        assertEquals(CellState.OFFHOOK, ModeMap.cellOf(2))
        assertEquals(CellState.OFFHOOK, ModeMap.cellOf(5))
        assertEquals(CellState.IDLE, ModeMap.cellOf(0))
        assertEquals(CellState.IDLE, ModeMap.cellOf(3))     // VoIP is not cellular
        assertTrue(ModeMap.isVoip(3) && ModeMap.isVoip(6) && !ModeMap.isVoip(2))
    }

    @Test fun lite_cellularFromModeSequence_ringtoneInCallNormal() {
        // what the engine feeds the machine when it only has the audio mode
        val seq = listOf(1, 2, 0).map { ModeMap.cellOf(it) }
        assertTrue(ev(CallEvent.Cellular(seq[0]), 0).isEmpty())
        assertEquals(listOf(CallAction.Start(SourceKind.CELLULAR, "incoming")), ev(CallEvent.Cellular(seq[1]), 2_000))
        assertEquals(listOf(CallAction.Stop(SourceKind.CELLULAR)), ev(CallEvent.Cellular(seq[2]), 9_000))
    }

    // ---- 0.2.0: Tami's WhatsApp call F78F2411 came out as "incoming" + a 2 s "whatsapp" file ----

    @Test fun whatsappReportedAsTelephony_isRelabelledWhatsapp() {
        ev(CallEvent.Cellular(CellState.RINGING), 0)
        assertEquals(listOf(CallAction.Start(SourceKind.CELLULAR, "incoming")), ev(CallEvent.Cellular(CellState.OFFHOOK), 1_000))
        ev(CallEvent.VoipHint("com.whatsapp"), 1_100)
        assertEquals(listOf(CallAction.Relabel("whatsapp")), ev(CallEvent.AudioMode(true), 1_200))
        assertTrue(ev(CallEvent.Tick, 2_000).isEmpty())                 // relabel once
        assertEquals(listOf(CallAction.Stop(SourceKind.CELLULAR)), ev(CallEvent.Cellular(CellState.IDLE), 59_000))
    }

    @Test fun realPhoneCall_keepsNumberLabel_evenIfModeFlickers() {
        ev(CallEvent.Cellular(CellState.RINGING, "+97250"), 0)
        ev(CallEvent.Cellular(CellState.OFFHOOK), 1_000)
        assertTrue(ev(CallEvent.AudioMode(true), 1_200).isEmpty())
    }

    @Test fun noSecondSession_whenModeLingersAfterHangup() {
        ev(CallEvent.Cellular(CellState.OFFHOOK), 0)
        ev(CallEvent.AudioMode(true), 500)
        assertEquals(listOf(CallAction.Stop(SourceKind.CELLULAR)), ev(CallEvent.Cellular(CellState.IDLE), 58_000))
        // WhatsApp keeps MODE_IN_COMMUNICATION a few seconds after the hang-up: must NOT start a "whatsapp" file
        assertTrue(ev(CallEvent.Tick, 60_000).isEmpty())
        assertTrue(ev(CallEvent.Tick, 70_000).isEmpty())
        assertNull(sm.recording)
        ev(CallEvent.AudioMode(false), 71_000)
        // a genuinely new VoIP call later records normally
        ev(CallEvent.AudioMode(true), 80_000)
        assertEquals(listOf(CallAction.Start(SourceKind.VOIP, "voip")), ev(CallEvent.Tick, 81_600))
    }

    @Test fun cooldown_blocksRestartWithin5s() {
        ev(CallEvent.AudioMode(true), 0); ev(CallEvent.Tick, 1_500)
        ev(CallEvent.AudioMode(false), 10_000); ev(CallEvent.Tick, 13_000)    // stopped at 13 s
        assertNull(sm.recording)
        ev(CallEvent.AudioMode(true), 14_000)
        assertTrue(ev(CallEvent.Tick, 16_000).isEmpty())                     // held, but within cooldown
        assertEquals(1, ev(CallEvent.Tick, 18_000).size)                     // after 5 s: a new call
        assertTrue(ev(CallEvent.Cellular(CellState.OFFHOOK), 18_100).isEmpty())
    }
}
