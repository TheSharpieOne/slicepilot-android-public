package world.yemyat.slicepilot.cloud

import org.junit.Assert.assertEquals
import org.junit.Test
import org.json.JSONObject

class LanPrintMonitorTest {

    private val fullStatus = JSONObject(
        """
        {
            "error_code": 0,
            "machine_status": { "status": 2, "sub_status": 2075, "progress": 45 },
            "print_status": {
                "filename": "benchy.gcode",
                "current_layer": 225,
                "total_layer": 500,
                "print_duration": 3600,
                "total_duration": 8000,
                "remaining_time_sec": 4400,
                "progress": 45,
                "state": "printing"
            },
            "extruder": { "temperature": 215.0, "target": 220 },
            "heater_bed": { "temperature": 58.5, "target": 60 },
            "ztemperature_sensor": { "temperature": 33.0 },
            "fans": {
                "fan": { "speed": 255, "rpm": 5000 },
                "aux_fan": { "speed": 178, "rpm": 3500 },
                "box_fan": { "speed": 25, "rpm": 800 }
            },
            "led": { "status": 1 },
            "gcode_move_inf": { "x": 88.1, "y": 139.9, "z": 1.6, "speed": 9019, "speed_mode": 2 }
        }
        """.trimIndent()
    )

    @Test
    fun parseFullStatus() {
        val s = LanPrintMonitor.mergePrintStatus(PrintStatus(), fullStatus)
        assertEquals(PrintJobState.PRINTING, s.state)
        assertEquals("benchy.gcode", s.filename)
        assertEquals(45, s.progress)
        assertEquals(225, s.currentLayer)
        assertEquals(500, s.totalLayer)
        assertEquals(3600, s.elapsedSec)
        assertEquals(4400, s.remainingSec)
        assertEquals(215f, s.nozzleTemp, 0.001f)
        assertEquals(220f, s.nozzleTarget, 0.001f)
        assertEquals(58.5f, s.bedTemp, 0.001f)
        assertEquals(60f, s.bedTarget, 0.001f)
        assertEquals(2, s.speedMode)
        assertEquals(150, s.speedPercent)
        assertEquals(33f, s.chamberTemp, 0.001f)
        assertEquals(255, s.partFanSpeed)
        assertEquals(178, s.auxFanSpeed)
        assertEquals(25, s.boxFanSpeed)
        assertEquals(true, s.lightOn)
        assertEquals(true, s.live)
    }

    @Test
    fun deltaUpdateKeepsUnseenFields() {
        val base = LanPrintMonitor.mergePrintStatus(PrintStatus(), fullStatus)
        val delta = JSONObject(
            """
            {
                "error_code": 0,
                "machine_status": { "progress": 46 },
                "print_status": { "current_layer": 230, "print_duration": 3650 }
            }
            """.trimIndent()
        )
        val s = LanPrintMonitor.mergePrintStatus(base, delta)
        assertEquals(46, s.progress)
        assertEquals(230, s.currentLayer)
        assertEquals(3650, s.elapsedSec)
        // Fields absent from the delta keep their previous values.
        assertEquals(500, s.totalLayer)
        assertEquals("benchy.gcode", s.filename)
        assertEquals(PrintJobState.PRINTING, s.state)
        assertEquals(215f, s.nozzleTemp, 0.001f)
        assertEquals(4400, s.remainingSec)
    }

    @Test
    fun pausedSubStatusMapsToPaused() {
        val delta = JSONObject(
            """{ "machine_status": { "status": 2, "sub_status": 2502 } }"""
        )
        val s = LanPrintMonitor.mergePrintStatus(
            LanPrintMonitor.mergePrintStatus(PrintStatus(), fullStatus),
            delta,
        )
        assertEquals(PrintJobState.PAUSED, s.state)
    }

    @Test
    fun cancelledStateMapsToStopped() {
        val delta = JSONObject(
            """{ "print_status": { "state": "cancelled" } }"""
        )
        val s = LanPrintMonitor.mergePrintStatus(
            LanPrintMonitor.mergePrintStatus(PrintStatus(), fullStatus),
            delta,
        )
        assertEquals(PrintJobState.STOPPED, s.state)
        assertEquals(true, s.state.isTerminal)
    }

    @Test
    fun completedSubStatusMapsToCompleted() {
        val delta = JSONObject(
            """{ "machine_status": { "status": 2, "sub_status": 2077 } }"""
        )
        val s = LanPrintMonitor.mergePrintStatus(
            LanPrintMonitor.mergePrintStatus(PrintStatus(), fullStatus),
            delta,
        )
        assertEquals(PrintJobState.COMPLETED, s.state)
    }

    @Test
    fun remainingTimeDerivedFromDurations() {
        val delta = JSONObject(
            """{ "print_status": { "total_duration": 8000, "print_duration": 3600 } }"""
        )
        val s = LanPrintMonitor.mergePrintStatus(PrintStatus(), delta)
        assertEquals(4400, s.remainingSec)
    }

    @Test
    fun wrappedReportValueDeltaIsUnpacked() {
        val delta = JSONObject(
            """{ "reportValue": "{\"print_status\":{\"progress\":80,\"state\":\"paused\"}}" }"""
        )
        val s = LanPrintMonitor.mergePrintStatus(
            LanPrintMonitor.mergePrintStatus(PrintStatus(), fullStatus),
            delta,
        )
        assertEquals(80, s.progress)
        assertEquals(PrintJobState.PAUSED, s.state)
        // Unrelated fields survive the merge.
        assertEquals(500, s.totalLayer)
    }

    @Test
    fun mapJobStatePrefersPrintStateString() {
        assertEquals(
            PrintJobState.PAUSED,
            LanPrintMonitor.mapJobState("paused", 2, 2075, PrintJobState.PRINTING),
        )
        assertEquals(
            PrintJobState.ERROR,
            LanPrintMonitor.mapJobState(null, 14, null, PrintJobState.PRINTING),
        )
        assertEquals(
            PrintJobState.IDLE,
            LanPrintMonitor.mapJobState(null, 1, null, PrintJobState.PRINTING),
        )
        // Idle printer at the main screen is Idle, not a stuck terminal state.
        assertEquals(
            PrintJobState.IDLE,
            LanPrintMonitor.mapJobState("standby", 1, null, PrintJobState.CONNECTING),
        )
    }

    @Test
    fun explicitIdleReleasesLatchedTerminalState() {
        // A latched STOPPED must not show "Print stopped" forever: once the printer
        // reports idle ("standby" / machine status 1), the state unlatches to Idle.
        assertEquals(
            PrintJobState.IDLE,
            LanPrintMonitor.mapJobState("standby", null, null, PrintJobState.STOPPED),
        )
        assertEquals(
            PrintJobState.IDLE,
            LanPrintMonitor.mapJobState(null, 1, null, PrintJobState.COMPLETED),
        )
        // CC2 idle/manual-ready machine status 26 (the fan-control gate in Matrix).
        assertEquals(
            PrintJobState.IDLE,
            LanPrintMonitor.mapJobState(null, 26, 2600, PrintJobState.STOPPED),
        )
        // Late printing echoes still latch (the anti-flicker rule is unchanged).
        assertEquals(
            PrintJobState.STOPPED,
            LanPrintMonitor.mapJobState("printing", null, null, PrintJobState.STOPPED),
        )
    }

    @Test
    fun stopStateLatchesAgainstLatePrintingStatus() {
        // Observed on-device: after 1022 the CC2 keeps streaming printing status for seconds,
        // and the 30 s full-status resync can deliver stale printing after STOPPED. The UI
        // must not flicker back to Printing.
        assertEquals(
            PrintJobState.STOPPING,
            LanPrintMonitor.mapJobState(null, 2, 2075, PrintJobState.STOPPING),
        )
        assertEquals(
            PrintJobState.STOPPING,
            LanPrintMonitor.mapJobState("printing", null, null, PrintJobState.STOPPING),
        )
        assertEquals(
            PrintJobState.STOPPED,
            LanPrintMonitor.mapJobState(null, 2, 2075, PrintJobState.STOPPED),
        )
        assertEquals(
            PrintJobState.STOPPED,
            LanPrintMonitor.mapJobState("printing", null, null, PrintJobState.STOPPED),
        )
        assertEquals(
            PrintJobState.COMPLETED,
            LanPrintMonitor.mapJobState(null, 2, 2075, PrintJobState.COMPLETED),
        )
        // The real stop confirmation still lands.
        assertEquals(
            PrintJobState.STOPPED,
            LanPrintMonitor.mapJobState(null, 3, 2504, PrintJobState.STOPPING),
        )
        // Non-terminal transitions keep working (resume: PAUSED -> printing).
        assertEquals(
            PrintJobState.PRINTING,
            LanPrintMonitor.mapJobState(null, 2, 2075, PrintJobState.PAUSED),
        )
    }

    @Test
    fun remainingEstimateBlendsWithObservedRate() {
        // The printer's linear estimate (600 s left at 50%) is too short when the print has
        // already taken an hour: the observed rate estimate (3600 s) wins.
        val json = JSONObject(
            """{"print_status":{"progress":50,"print_duration":3600,"remaining_time_sec":600}}""",
        )
        assertEquals(3600, LanPrintMonitor.mergePrintStatus(PrintStatus(), json).remainingSec)
        // A longer printer estimate (endgame tower/purge moves) is preserved.
        val json2 = JSONObject(
            """{"print_status":{"progress":50,"print_duration":600,"remaining_time_sec":3000}}""",
        )
        assertEquals(3000, LanPrintMonitor.mergePrintStatus(PrintStatus(), json2).remainingSec)
        // Below 5% progress the observed estimate is too noisy to use.
        val json3 = JSONObject(
            """{"print_status":{"progress":2,"print_duration":300,"remaining_time_sec":9000}}""",
        )
        assertEquals(9000, LanPrintMonitor.mergePrintStatus(PrintStatus(), json3).remainingSec)
    }

    @Test
    fun cc1PrintStateMapping() {
        assertEquals(PrintJobState.PRINTING, LanPrintMonitorCC1.mapCc1PrintState(13, PrintJobState.IDLE))
        assertEquals(PrintJobState.PAUSED, LanPrintMonitorCC1.mapCc1PrintState(6, PrintJobState.PRINTING))
        assertEquals(PrintJobState.STOPPED, LanPrintMonitorCC1.mapCc1PrintState(8, PrintJobState.PRINTING))
        assertEquals(PrintJobState.COMPLETED, LanPrintMonitorCC1.mapCc1PrintState(9, PrintJobState.PRINTING))
        assertEquals(PrintJobState.ERROR, LanPrintMonitorCC1.mapCc1PrintState(14, PrintJobState.PRINTING))
        // Terminal states latch: late status frames must not resurrect the job…
        assertEquals(PrintJobState.STOPPED, LanPrintMonitorCC1.mapCc1PrintState(13, PrintJobState.STOPPED))
        // …while explicit idle (0) releases the latch (printer back at its main screen).
        assertEquals(PrintJobState.IDLE, LanPrintMonitorCC1.mapCc1PrintState(0, PrintJobState.STOPPED))
        // Resin-only and unknown codes keep the previous state.
        assertEquals(null, LanPrintMonitorCC1.mapCc1PrintState(3, PrintJobState.PRINTING))
    }

    @Test
    fun cc1StatusParsesPrintingPayload() {
        val json = JSONObject(
            """{
              "TempOfHotbed": 50.2, "TempTargetHotbed": 50,
              "TempOfNozzle": 212.5, "TempTargetNozzle": 215,
              "TempOfBox": 29.3,
              "CurrentFanSpeed": {"ModelFan": 58, "AuxiliaryFan": 0, "BoxFan": 68},
              "LightStatus": {"SecondLight": 1},
              "PrintInfo": {
                "Status": 13, "CurrentLayer": 34, "TotalLayer": 438,
                "CurrentTicks": 365, "TotalTicks": 4504,
                "Filename": "benchy.gcode", "PrintSpeedPct": 100, "Progress": 9
              }
            }""".trimIndent(),
        )
        val s = LanPrintMonitorCC1.mapCc1Status(PrintStatus(), json)
        assertEquals(PrintJobState.PRINTING, s.state)
        assertEquals("benchy.gcode", s.filename)
        assertEquals(34, s.currentLayer)
        assertEquals(438, s.totalLayer)
        assertEquals(365, s.elapsedSec)
        assertEquals(9, s.progress)
        assertEquals(212.5f, s.nozzleTemp, 0.01f)
        assertEquals(215f, s.nozzleTarget, 0.01f)
        assertEquals(50.2f, s.bedTemp, 0.01f)
        assertEquals(29.3f, s.chamberTemp, 0.01f)
        assertEquals(58 * 255 / 100, s.partFanSpeed)
        assertEquals(68 * 255 / 100, s.boxFanSpeed)
        assertEquals(true, s.lightOn)
        assertEquals(4504 - 365, s.remainingSec)
        assertEquals(true, s.live)
    }

    @Test
    fun cc1StatusHandlesPairFormTemps() {
        // Older firmware: TempOfNozzle is [target, actual].
        val json = JSONObject("""{"TempOfNozzle": [215.0, 210.5]}""")
        val s = LanPrintMonitorCC1.mapCc1Status(PrintStatus(), json)
        assertEquals(210.5f, s.nozzleTemp, 0.01f)
        assertEquals(215f, s.nozzleTarget, 0.01f)
    }

    @Test
    fun ledStatusParsesPowerBrightnessAndNestedShapes() {
        val fromPower = LanPrintMonitor.mergePrintStatus(PrintStatus(), JSONObject("""{"led": {"power": 1}}"""))
        assertEquals(true, fromPower.lightOn)
        val fromBrightness = LanPrintMonitor.mergePrintStatus(fromPower, JSONObject("""{"led": {"brightness": 0}}"""))
        assertEquals(false, fromBrightness.lightOn)
        val fromNested = LanPrintMonitor.mergePrintStatus(fromBrightness, JSONObject("""{"led": {"led": {"status": 1}}}"""))
        assertEquals(true, fromNested.lightOn)
    }

    @Test
    fun mergeSnapshotWithLivePreservesFullFieldsAndAdvancesProgress() {
        val snapshot =
            PrintStatus(
                state = PrintJobState.PRINTING,
                filename = "insole.gcode",
                progress = 18,
                currentLayer = 4,
                totalLayer = 32,
                elapsedSec = 1380,
                nozzleTemp = 230f,
                nozzleTarget = 230f,
                bedTemp = 34f,
                bedTarget = 35f,
                lightOn = true,
                live = true,
            )
        val mqttDelta =
            PrintStatus(
                state = PrintJobState.PRINTING,
                filename = "",
                progress = 19,
                currentLayer = 5,
                totalLayer = 0,
                elapsedSec = 1405,
                lightOn = null,
                live = true,
            )
        val merged = MqttManager.mergeSnapshotWithLive(snapshot = snapshot, live = mqttDelta)
        assertEquals("insole.gcode", merged.filename)
        assertEquals(32, merged.totalLayer)
        assertEquals(5, merged.currentLayer)
        assertEquals(19, merged.progress)
        assertEquals(1405, merged.elapsedSec)
        assertEquals(230f, merged.nozzleTarget, 0.01f)
        assertEquals(true, merged.lightOn)
    }

    @Test
    fun mergePrintStatusKeepsCompleteWhenMachineStatusIsAlreadyIdle() {
        val printing = LanPrintMonitor.mergePrintStatus(PrintStatus(), fullStatus)
        val finishedPacket = JSONObject(
            """
            {
                "machine_status": { "status": 1, "sub_status": 2600 },
                "print_status": { "state": "complete", "progress": 100 }
            }
            """.trimIndent(),
        )
        val completed = LanPrintMonitor.mergePrintStatus(printing, finishedPacket)
        assertEquals(PrintJobState.COMPLETED, completed.state)

        // Once print_status moves to standby, the printer unlatches to IDLE.
        val standbyPacket = JSONObject(
            """
            {
                "machine_status": { "status": 1, "sub_status": 2600 },
                "print_status": { "state": "standby" }
            }
            """.trimIndent(),
        )
        val idle = LanPrintMonitor.mergePrintStatus(completed, standbyPacket)
        assertEquals(PrintJobState.IDLE, idle.state)
    }

    @Test
    fun mergePrintStatusFallsBackToMachineStatusOnUnknownStateString() {
        val printing = LanPrintMonitor.mergePrintStatus(PrintStatus(), fullStatus)
        val packet = JSONObject(
            """
            {
                "machine_status": { "status": 2, "sub_status": 2502 },
                "print_status": { "state": "mystery_state" }
            }
            """.trimIndent(),
        )
        val paused = LanPrintMonitor.mergePrintStatus(printing, packet)
        assertEquals(PrintJobState.PAUSED, paused.state)
    }

    @Test
    fun mergePrintStatusParsesAndRetainsCameraConnectedFlag() {
        val noCam =
            LanPrintMonitor.mergePrintStatus(
                PrintStatus(),
                JSONObject("""{"external_device": {"camera": false, "u_disk": false}}"""),
            )
        assertEquals(false, noCam.cameraConnected)

        // Delta without external_device retains the previously reported cameraConnected state.
        val delta =
            LanPrintMonitor.mergePrintStatus(
                noCam,
                JSONObject("""{"heater_bed": {"temperature": 60.0}}"""),
            )
        assertEquals(false, delta.cameraConnected)

        // Top-level camera_connected (numeric or boolean) updates the flag when attached.
        val attached =
            LanPrintMonitor.mergePrintStatus(
                delta,
                JSONObject("""{"camera_connected": 1}"""),
            )
        assertEquals(true, attached.cameraConnected)
    }

    @Test
    fun handlePayloadPublishesCc2CanvasFilamentToMonitorFlow() {
        val monitor = LanPrintMonitor()
        assertEquals(null, monitor.filament.value)

        monitor.handlePayload(
            """
            {
                "id": 2005,
                "method": 2005,
                "result": {
                    "canvas_info": {
                        "active_tray_id": 1,
                        "canvas_list": [{
                            "canvas_id": 0,
                            "tray_list": [
                                {"tray_id": 0, "filament_type": "PLA", "filament_color": "000000", "status": 1},
                                {"tray_id": 1, "filament_type": "PETG", "filament_color": "FFFFFF", "status": 1}
                            ]
                        }]
                    }
                }
            }
            """.trimIndent(),
        )

        val info = monitor.filament.value
        assertEquals(true, info?.present)
        assertEquals("PETG", info?.name)
        assertEquals("#FFFFFF", info?.colorHex)
        assertEquals(2, info?.trays?.size)
        assertEquals(false, monitor.isConnectedTo("192.168.1.50", "SN123", "123456"))
    }

    @Test
    fun transientRegistrationSlotErrorsAndStartPrintReplyCodes() {
        assertEquals(true, LanPrintManager.isTransientRegistrationSlotError("too many clients"))
        assertEquals(true, LanPrintManager.isTransientRegistrationSlotError("Printer registration failed: already registered"))
        assertEquals(
            true,
            LanPrintManager.isTransientRegistrationSlotError(
                LanPrintManager.friendlyLanError("192.168.1.50", "Printer registration failed: too many clients"),
            ),
        )
        assertEquals(false, LanPrintManager.isTransientRegistrationSlotError(LanPrintManager.ACCESS_CODE_REJECTED_MESSAGE))
        assertEquals(false, LanPrintManager.isTransientRegistrationSlotError("Printer rejected start (error 1009)"))

        assertEquals(0, LanPrintMonitor.parseStartPrintErrorCode(JSONObject("""{"id":3001,"result":{"error_code":0}}""")))
        assertEquals(1009, LanPrintMonitor.parseStartPrintErrorCode(JSONObject("""{"id":3001,"result":{"error_code":1009}}""")))
        assertEquals(0, LanPrintMonitor.parseStartPrintErrorCode(JSONObject("""{"id":3001,"result":{"code":0}}""")))
        assertEquals(-1, LanPrintMonitor.parseStartPrintErrorCode(JSONObject("""{"id":3001}""")))
    }

    @Test
    fun parseReportStatusDataReadsGcodeMoveInfSpeedMode() {
        val data =
            JSONObject(
                """
                {
                    "machine_status": [
                        {"reportLinkKey": "status", "reportValue": "2"}
                    ],
                    "print_status": [
                        {"reportLinkKey": "state", "reportValue": "printing"},
                        {"reportLinkKey": "filename", "reportValue": "benchy.gcode"}
                    ],
                    "gcode_move_inf": [
                        {"reportLinkKey": "speed_mode", "reportValue": "0"},
                        {"reportLinkKey": "x", "reportValue": "42.5"}
                    ]
                }
                """.trimIndent(),
            )
        val parsed = ElegooCloudClient.parseReportStatusData(data)!!
        assertEquals(PrintJobState.PRINTING, parsed.state)
        assertEquals(0, parsed.speedMode)
        assertEquals(50, parsed.speedPercent)
        assertEquals(true, parsed.speedModeReported)

        val wrappedData =
            JSONObject(
                """
                {
                    "print_status": [
                        {"reportLinkKey": "state", "reportValue": "printing"}
                    ],
                    "gcode_move_inf": [
                        {"reportLinkKey": "gcode_move_inf", "reportValue": "{\"speed_mode\": 3, \"speed\": 12000}"}
                    ]
                }
                """.trimIndent(),
            )
        val wrapped = ElegooCloudClient.parseReportStatusData(wrappedData)!!
        assertEquals(3, wrapped.speedMode)
        assertEquals(200, wrapped.speedPercent)
        assertEquals(true, wrapped.speedModeReported)

        val withoutSpeed =
            JSONObject(
                """
                {
                    "print_status": [
                        {"reportLinkKey": "state", "reportValue": "printing"}
                    ]
                }
                """.trimIndent(),
            )
        val noSpeed = ElegooCloudClient.parseReportStatusData(withoutSpeed)!!
        assertEquals(1, noSpeed.speedMode)
        assertEquals(false, noSpeed.speedModeReported)
    }

    @Test
    fun mergePrintStatusParsesAlternateCc2SpeedShapes() {
        val fromJsonString =
            LanPrintMonitor.mergePrintStatus(
                PrintStatus(),
                JSONObject("""{"gcode_move_inf": "{\"speed_mode\": 0}"}"""),
            )
        assertEquals(0, fromJsonString.speedMode)
        assertEquals(true, fromJsonString.speedModeReported)

        val fromSpeedFactor =
            LanPrintMonitor.mergePrintStatus(
                PrintStatus(),
                JSONObject("""{"gcode_move": {"speed_factor": 0.5}}"""),
            )
        assertEquals(0, fromSpeedFactor.speedMode)
        assertEquals(true, fromSpeedFactor.speedModeReported)

        val unrelatedDelta =
            LanPrintMonitor.mergePrintStatus(
                PrintStatus(),
                JSONObject("""{"extruder": {"temperature": 215.0}}"""),
            )
        assertEquals(1, unrelatedDelta.speedMode)
        assertEquals(false, unrelatedDelta.speedModeReported)
    }

    @Test
    fun mergeSnapshotWithLivePreservesLiveSpeedWhenSnapshotOmitsGcodeMoveInf() {
        val snapshotWithoutSpeed =
            PrintStatus(
                state = PrintJobState.PRINTING,
                filename = "benchy.gcode",
                progress = 20,
                speedMode = 1,
                speedModeReported = false,
                live = true,
            )
        val liveSilent =
            PrintStatus(
                state = PrintJobState.PRINTING,
                filename = "benchy.gcode",
                progress = 21,
                speedMode = 0,
                speedModeReported = true,
                live = true,
            )
        val merged = MqttManager.mergeSnapshotWithLive(snapshot = snapshotWithoutSpeed, live = liveSilent)
        assertEquals(0, merged.speedMode)
        assertEquals(50, merged.speedPercent)
        assertEquals(true, merged.speedModeReported)

        val snapshotWithSport = snapshotWithoutSpeed.copy(speedMode = 2, speedModeReported = true)
        val updated = MqttManager.mergeSnapshotWithLive(snapshot = snapshotWithSport, live = liveSilent)
        assertEquals(2, updated.speedMode)
        assertEquals(true, updated.speedModeReported)
    }

    @Test
    fun applySpeedHoldPreventsInstantSnapBackAndAcceptsConfirmation() {
        val optimisticSilent = PrintStatus(state = PrintJobState.PRINTING, speedMode = 0, speedModeReported = false, live = true)
        val staleBalancedDelta = PrintStatus(state = PrintJobState.PRINTING, speedMode = 1, speedModeReported = true, live = true)

        // Stale in-flight delta arriving 200 ms after clicking Silent must stay Silent.
        val held =
            LanPrintMonitor.applySpeedHold(
                prev = optimisticSilent,
                incoming = staleBalancedDelta,
                pendingMode = 0,
                pendingPercent = null,
                pendingUntilMs = 12_000L,
                nowMs = 200L,
            )
        assertEquals(0, held.status.speedMode)
        assertEquals(false, held.clearPending)

        // Unreported delta does not prematurely clear the hold.
        val unreportedDelta = PrintStatus(state = PrintJobState.PRINTING, speedMode = 0, speedModeReported = false, live = true)
        val stillHolding =
            LanPrintMonitor.applySpeedHold(
                prev = held.status,
                incoming = unreportedDelta,
                pendingMode = 0,
                pendingPercent = null,
                pendingUntilMs = 12_000L,
                nowMs = 500L,
            )
        assertEquals(0, stillHolding.status.speedMode)
        assertEquals(false, stillHolding.clearPending)

        // Printer confirms Silent -> hold clears.
        val confirmedSilent = PrintStatus(state = PrintJobState.PRINTING, speedMode = 0, speedModeReported = true, live = true)
        val confirmed =
            LanPrintMonitor.applySpeedHold(
                prev = stillHolding.status,
                incoming = confirmedSilent,
                pendingMode = 0,
                pendingPercent = null,
                pendingUntilMs = 12_000L,
                nowMs = 1_200L,
            )
        assertEquals(0, confirmed.status.speedMode)
        assertEquals(true, confirmed.status.speedModeReported)
        assertEquals(true, confirmed.clearPending)

        // Subsequent touchscreen change to Sport updates immediately once hold is cleared.
        val touchscreenSport = PrintStatus(state = PrintJobState.PRINTING, speedMode = 2, speedModeReported = true, live = true)
        val afterTouchscreen =
            LanPrintMonitor.applySpeedHold(
                prev = confirmed.status,
                incoming = touchscreenSport,
                pendingMode = null,
                pendingPercent = null,
                pendingUntilMs = 0L,
                nowMs = 5_000L,
            )
        assertEquals(2, afterTouchscreen.status.speedMode)
        assertEquals(false, afterTouchscreen.clearPending)

        // Subsequent snapshot omitting speed carries forward Sport instead of resetting to Balanced.
        val snapshotNoSpeed = PrintStatus(state = PrintJobState.PRINTING, speedMode = 1, speedModeReported = false, live = true)
        val carried =
            LanPrintMonitor.applySpeedHold(
                prev = afterTouchscreen.status,
                incoming = snapshotNoSpeed,
                pendingMode = null,
                pendingPercent = null,
                pendingUntilMs = 0L,
                nowMs = 10_000L,
            )
        assertEquals(2, carried.status.speedMode)
        assertEquals(true, carried.status.speedModeReported)

        // Even if firmware never reports speed_mode and the hold expires, Silent is preserved.
        val expiredNoSpeed =
            LanPrintMonitor.applySpeedHold(
                prev = optimisticSilent,
                incoming = snapshotNoSpeed,
                pendingMode = 0,
                pendingPercent = null,
                pendingUntilMs = 12_000L,
                nowMs = 15_000L,
            )
        assertEquals(0, expiredNoSpeed.status.speedMode)
        assertEquals(true, expiredNoSpeed.clearPending)
    }

    @Test
    fun lanMonitorSetPrintSpeedKeepsOptimisticModeAcrossRoutineDeltas() {
        val monitor = LanPrintMonitor()
        monitor.handlePayload(
            """
            {
                "id": 1002,
                "method": 1002,
                "result": {
                    "print_status": {"state": "printing", "filename": "cube.gcode", "progress": 10},
                    "gcode_move_inf": {"speed_mode": 1}
                }
            }
            """.trimIndent(),
        )
        assertEquals(1, monitor.status.value?.speedMode)
        assertEquals(true, monitor.status.value?.speedModeReported)

        // User selects Silent -> cached monitor status flips optimistically without marking confirmed.
        monitor.setPrintSpeed(mode = 0)
        assertEquals(0, monitor.status.value?.speedMode)
        assertEquals(false, monitor.status.value?.speedModeReported)

        // Routine 6000 delta without gcode_move_inf must NOT snap monitor status back to Balanced.
        monitor.handlePayload(
            """
            {
                "id": 42,
                "method": 6000,
                "result": {
                    "extruder": {"temperature": 218.5},
                    "print_status": {"progress": 11}
                }
            }
            """.trimIndent(),
        )
        assertEquals(0, monitor.status.value?.speedMode)
        assertEquals(false, monitor.status.value?.speedModeReported)

        // Confirmation from printer marks speedModeReported = true.
        monitor.handlePayload(
            """
            {
                "id": 43,
                "method": 6000,
                "result": {
                    "gcode_move_inf": {"speed_mode": 0}
                }
            }
            """.trimIndent(),
        )
        assertEquals(0, monitor.status.value?.speedMode)
        assertEquals(true, monitor.status.value?.speedModeReported)
        monitor.shutdown()
    }
}
