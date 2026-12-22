package org.softether.android

import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.softether.android.directory.Relay

class AutoConnectTest {
    private fun relay(
        ip: String,
        host: String = "vpn-$ip.opengw.net",
        country: String = "Japan",
        countryCode: String? = "JP",
        score: Long? = 1000L,
        speed: Long? = 10_000_000L,
        tcp: Int? = 443,
        udp: Boolean = true,
    ) = Relay(
        ip = ip,
        host = host,
        country = country,
        score = score,
        ping = 20,
        speed = speed,
        sessions = 5,
        logging = "2 Weeks",
        tcp = tcp,
        udp = udp,
        udpPort = if (udp) 5555 else null,
        countryCode = countryCode,
    )

    @Test fun plannerAppliesTimeoutAndOrderingThresholds() {
        assertEquals(AutoConnectOrder.SCORE, AutoConnectPlanner.orderForAttempt(1))
        assertNull(AutoConnectPlanner.timeoutForAttempt(1))
        assertEquals(AutoConnectOrder.SCORE, AutoConnectPlanner.orderForAttempt(2))
        assertNull(AutoConnectPlanner.timeoutForAttempt(2))

        for (attempt in 3..10) {
            assertEquals(AutoConnectOrder.SCORE, AutoConnectPlanner.orderForAttempt(attempt))
            assertEquals(5_000L, AutoConnectPlanner.timeoutForAttempt(attempt))
        }

        assertEquals(AutoConnectOrder.SPEED, AutoConnectPlanner.orderForAttempt(11))
        assertEquals(5_000L, AutoConnectPlanner.timeoutForAttempt(11))
        assertEquals(AutoConnectOrder.SPEED, AutoConnectPlanner.orderForAttempt(25))
        assertEquals(5_000L, AutoConnectPlanner.timeoutForAttempt(25))
    }

    @Test fun plannerSelectsByScoreThenSwitchesToSpeedAndRespectsExclusions() {
        val highScoreSlow = relay("1.1.1.1", score = 9_000, speed = 5_000_000, country = "Japan", countryCode = "JP")
        val lowScoreFast = relay("2.2.2.2", score = 100, speed = 900_000_000, country = "United States", countryCode = "US")
        val udpOnly = relay("3.3.3.3", score = 5_000, speed = 50_000_000, tcp = null, udp = true, country = "Germany", countryCode = "DE")
        val unusable = relay("4.4.4.4", score = 99_999, speed = 999_000_000, tcp = null, udp = false)
        val relays = listOf(unusable, lowScoreFast, udpOnly, highScoreSlow)

        val first = AutoConnectPlanner.nextCandidate(relays, attempt = 1, triedIps = emptySet(), skippedCountries = emptySet())
        assertEquals("1.1.1.1", first?.relay?.ip)
        assertEquals(Transport.TCP, first?.transport)
        assertNull(first?.timeoutMs)

        val skipJapan = AutoConnectPlanner.nextCandidate(relays, attempt = 3, triedIps = emptySet(), skippedCountries = setOf("JP"))
        assertEquals("3.3.3.3", skipJapan?.relay?.ip)
        assertEquals(Transport.UDP, skipJapan?.transport)
        assertEquals(5_000L, skipJapan?.timeoutMs)

        val afterTenth = AutoConnectPlanner.nextCandidate(
            relays = relays,
            attempt = 11,
            triedIps = setOf("1.1.1.1"),
            skippedCountries = emptySet(),
        )
        assertEquals("2.2.2.2", afterTenth?.relay?.ip)
        assertEquals(AutoConnectOrder.SPEED, afterTenth?.order)
        assertEquals(5_000L, afterTenth?.timeoutMs)
    }

    @Test fun runnerWaitsForFullTimeoutOnFirstTwoThenUsesFiveSecondTimeoutAndSwitchesToSpeedAfterTen() = runBlocking {
        // 10 high-score slow relays, plus 2 low-score relays where one is fastest.
        val scoreRelays = (1..10).map { i ->
            relay(
                ip = "10.0.0.$i",
                country = "Country $i",
                countryCode = null,
                score = 10_000L - i * 100L,
                speed = 1_000_000L * i,
            )
        }
        val slowTail = relay("10.0.1.1", country = "Slowland", countryCode = null, score = 500L, speed = 2_000_000L)
        val fastest = relay("10.0.1.2", country = "Fastland", countryCode = null, score = 100L, speed = 500_000_000L)
        val allRelays = scoreRelays + slowTail + fastest

        val engine = MutableStateFlow(TunnelState())
        val clock = AtomicLong(0L)
        val autoAdvanceClock = AtomicBoolean(false)
        val ids = AtomicLong(1L)
        val attempted = mutableListOf<Triple<String, Int, Long?>>()
        var runnerRef: AutoConnectRunner? = null
        var currentAttemptId = 0L

        val runner = AutoConnectRunner(
            engineState = engine,
            connect = { target, transport, attemptId ->
                val currentCandidate = runnerRef!!.state.value.candidate!!
                attempted += Triple(target.ip, currentCandidate.attempt, currentCandidate.timeoutMs)
                currentAttemptId = attemptId
                engine.value = TunnelState(target.host, transport, TunnelPhase.CONNECTING, null, attemptId, target.ip)
                when (currentCandidate.attempt) {
                    1, 2 -> autoAdvanceClock.set(false)
                    in 3..10 -> autoAdvanceClock.set(true)
                    11 -> {
                        autoAdvanceClock.set(false)
                        engine.value = TunnelState(target.host, transport, TunnelPhase.CONNECTED, null, attemptId, target.ip)
                    }
                }
                true
            },
            stop = {},
            hasVpnPermission = { true },
            nextAttemptId = ids::getAndIncrement,
            nowMs = { if (autoAdvanceClock.get()) clock.addAndGet(2_600L) else clock.get() },
            tickMs = 1L,
        )
        runnerRef = runner

        val job = launch { runner.run(currentRelays = { allRelays }, awaitRelays = { allRelays }) }
        // Attempt 1: advance clock past 5s (to 12s) while CONNECTING; runner must NOT time out!
        while (attempted.size < 1) kotlinx.coroutines.delay(2)
        clock.addAndGet(12_000L)
        kotlinx.coroutines.delay(15)
        assertEquals(1, attempted.size)
        engine.value = TunnelState(error = "Relay connection timed out.", attemptId = currentAttemptId)

        // Attempt 2: advance clock past 5s (to 12s) while CONNECTING; runner must NOT time out!
        while (attempted.size < 2) kotlinx.coroutines.delay(2)
        clock.addAndGet(12_000L)
        kotlinx.coroutines.delay(15)
        assertEquals(2, attempted.size)
        engine.value = TunnelState(error = "Relay connection timed out.", attemptId = currentAttemptId)

        // Attempts 3..10 time out automatically at 5s, and Attempt 11 switches to speed and connects!
        job.join()

        assertEquals(11, attempted.size)
        // Attempts 1..10 follow descending score order.
        for (i in 1..10) {
            assertEquals("10.0.0.$i", attempted[i - 1].first)
            assertEquals(i, attempted[i - 1].second)
            val expectedTimeout = if (i <= 2) null else 5_000L
            assertEquals(expectedTimeout, attempted[i - 1].third)
        }
        // Attempt 11 switches to speed ordering -> picks "fastest" (10.0.1.2) instead of "slowTail" (10.0.1.1)!
        assertEquals("10.0.1.2", attempted[10].first)
        assertEquals(11, attempted[10].second)
        assertEquals(5_000L, attempted[10].third)
        assertEquals(AutoConnectStage.IDLE, runner.state.value.stage)
        assertEquals("10.0.1.2", runner.state.value.connectedRelay?.ip)
    }

    @Test fun runnerSkipCountrySkipsEntireCountryImmediatelyAndPreservesAttemptBudget() = runBlocking {
        val jp1 = relay("1.1.1.1", country = "Japan", countryCode = "JP", score = 9_000)
        val jp2 = relay("1.1.1.2", country = "Japan", countryCode = "JP", score = 8_000)
        val us1 = relay("2.2.2.1", country = "United States", countryCode = "US", score = 7_000)
        val allRelays = listOf(jp1, jp2, us1)

        val engine = MutableStateFlow(TunnelState())
        val ids = AtomicLong(1L)
        val tried = mutableListOf<Pair<String, Int>>()
        var runnerRef: AutoConnectRunner? = null

        val runner = AutoConnectRunner(
            engineState = engine,
            connect = { target, transport, attemptId ->
                tried += target.ip to runnerRef!!.state.value.candidate!!.attempt
                engine.value = TunnelState(target.host, transport, TunnelPhase.CONNECTING, null, attemptId, target.ip)
                if (target.ip == "1.1.1.1") {
                    runnerRef!!.skipCountry("JP")
                } else if (target.ip == "2.2.2.1") {
                    engine.value = TunnelState(target.host, transport, TunnelPhase.CONNECTED, null, attemptId, target.ip)
                }
                true
            },
            stop = {},
            hasVpnPermission = { true },
            nextAttemptId = ids::getAndIncrement,
            nowMs = { 0L },
            tickMs = 1L,
        )
        runnerRef = runner

        runner.run(currentRelays = { allRelays }, awaitRelays = { allRelays })

        // jp2 must never be attempted because JP was skipped; us1 keeps attempt #1 (full timeout).
        assertEquals(listOf("1.1.1.1" to 1, "2.2.2.1" to 1), tried)
        assertEquals("2.2.2.1", runner.state.value.connectedRelay?.ip)
        assertEquals(listOf("JP"), runner.state.value.skippedCountries.map { it.key })
    }

    @Test fun runnerStopsCleanlyWhenAllCountriesSkipped() = runBlocking {
        val jp1 = relay("1.1.1.1", country = "Japan", countryCode = "JP", score = 9_000)
        val jp2 = relay("1.1.1.2", country = "Japan", countryCode = "JP", score = 8_000)
        val engine = MutableStateFlow(TunnelState())
        val ids = AtomicLong(1L)
        var stopped = false
        var runnerRef: AutoConnectRunner? = null

        val runner = AutoConnectRunner(
            engineState = engine,
            connect = { target, transport, attemptId ->
                engine.value = TunnelState(target.host, transport, TunnelPhase.CONNECTING, null, attemptId, target.ip)
                runnerRef!!.skipCountry("JP")
                true
            },
            stop = { stopped = true },
            hasVpnPermission = { true },
            nextAttemptId = ids::getAndIncrement,
            nowMs = { 0L },
            tickMs = 1L,
        )
        runnerRef = runner

        runner.run(currentRelays = { listOf(jp1, jp2) }, awaitRelays = { listOf(jp1, jp2) })

        assertTrue(stopped)
        assertEquals(AutoConnectStage.FAILED, runner.state.value.stage)
        assertEquals(AutoConnectFailure.ALL_COUNTRIES_SKIPPED, runner.state.value.failure)
    }

    @Test fun runnerStopsWithoutAdvancingOnExternalCancelOrManualTakeover() = runBlocking {
        val r1 = relay("1.1.1.1", score = 9_000)
        val r2 = relay("2.2.2.2", score = 8_000)

        // Case 1: External user cancel (DISCONNECTING)
        val engine1 = MutableStateFlow(TunnelState())
        val tried1 = mutableListOf<String>()
        val runner1 = AutoConnectRunner(
            engineState = engine1,
            connect = { target, transport, attemptId ->
                tried1 += target.ip
                engine1.value = TunnelState(target.host, transport, TunnelPhase.DISCONNECTING, null, attemptId, target.ip)
                true
            },
            stop = {},
            hasVpnPermission = { true },
            nextAttemptId = AtomicLong(1L)::getAndIncrement,
            nowMs = { 0L },
            tickMs = 1L,
        )
        runner1.run(currentRelays = { listOf(r1, r2) }, awaitRelays = { listOf(r1, r2) })
        assertEquals(listOf("1.1.1.1"), tried1)
        assertEquals(AutoConnectStage.IDLE, runner1.state.value.stage)

        // Case 2: Manual takeover (different attemptId active) -> must NOT call stop()
        val engine2 = MutableStateFlow(TunnelState())
        var stopCalled = false
        val runner2 = AutoConnectRunner(
            engineState = engine2,
            connect = { _, transport, _ ->
                engine2.value = TunnelState("manual.opengw.net", transport, TunnelPhase.CONNECTING, null, 0L, "9.9.9.9")
                true
            },
            stop = { stopCalled = true },
            hasVpnPermission = { true },
            nextAttemptId = AtomicLong(1L)::getAndIncrement,
            nowMs = { 0L },
            tickMs = 1L,
        )
        runner2.run(currentRelays = { listOf(r1, r2) }, awaitRelays = { listOf(r1, r2) })
        assertFalse(stopCalled)
        assertEquals(AutoConnectStage.IDLE, runner2.state.value.stage)
    }

    @Test fun runnerPausesFastTimeoutWhileWaitingForNetwork() = runBlocking {
        val relays = (1..3).map { i -> relay("10.0.0.$i", score = 10_000L - i) }
        val engine = MutableStateFlow(TunnelState())
        val clock = AtomicLong(0L)
        val ids = AtomicLong(1L)
        var thirdAttemptId = 0L

        val runner = AutoConnectRunner(
            engineState = engine,
            connect = { target, transport, attemptId ->
                if (target.ip != "10.0.0.3") {
                    engine.value = TunnelState(error = "Relay connection failed.", attemptId = attemptId)
                } else {
                    thirdAttemptId = attemptId
                    engine.value = TunnelState(target.host, transport, TunnelPhase.WAITING_FOR_NETWORK, null, attemptId, target.ip)
                }
                true
            },
            stop = {},
            hasVpnPermission = { true },
            nextAttemptId = ids::getAndIncrement,
            nowMs = clock::get,
            tickMs = 5L,
        )

        val job = launch { runner.run(currentRelays = { relays }, awaitRelays = { relays }) }
        // Wait until runner reaches attempt 3 in WAITING_FOR_NETWORK
        while (thirdAttemptId == 0L || !runner.state.value.waitingForNetwork) {
            kotlinx.coroutines.delay(5)
        }
        // Advance clock by 20 seconds while waiting for network -> must NOT time out!
        clock.addAndGet(20_000L)
        kotlinx.coroutines.delay(25)
        assertTrue(job.isActive)
        assertEquals("10.0.0.3", runner.state.value.candidate?.relay?.ip)
        assertEquals(5_000L, runner.state.value.remainingTimeoutMs)

        // Now network comes back and connects!
        engine.value = TunnelState("vpn-10.0.0.3.opengw.net", Transport.TCP, TunnelPhase.CONNECTED, null, thirdAttemptId, "10.0.0.3")
        job.join()
        assertEquals("10.0.0.3", runner.state.value.connectedRelay?.ip)
    }

    @Test fun runnerReportsPermissionRevokedAndNoServersSafely() = runBlocking {
        val r1 = relay("1.1.1.1", score = 9_000)
        val engine = MutableStateFlow(TunnelState())

        val noServersRunner = AutoConnectRunner(
            engineState = engine,
            connect = { _, _, _ -> true },
            stop = {},
            hasVpnPermission = { true },
            nextAttemptId = AtomicLong(1L)::getAndIncrement,
            nowMs = { 0L },
            tickMs = 1L,
        )
        noServersRunner.run(currentRelays = { emptyList() }, awaitRelays = { emptyList() })
        assertEquals(AutoConnectStage.FAILED, noServersRunner.state.value.stage)
        assertEquals(AutoConnectFailure.NO_SERVERS, noServersRunner.state.value.failure)

        val revokedRunner = AutoConnectRunner(
            engineState = engine,
            connect = { _, _, _ -> true },
            stop = {},
            hasVpnPermission = { false },
            nextAttemptId = AtomicLong(1L)::getAndIncrement,
            nowMs = { 0L },
            tickMs = 1L,
        )
        revokedRunner.run(currentRelays = { listOf(r1) }, awaitRelays = { listOf(r1) })
        assertEquals(AutoConnectStage.FAILED, revokedRunner.state.value.stage)
        assertEquals(AutoConnectFailure.PERMISSION_REVOKED, revokedRunner.state.value.failure)
    }
}
