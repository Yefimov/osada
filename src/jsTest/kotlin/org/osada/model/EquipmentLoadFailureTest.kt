package org.osada.model

import kotlinx.browser.document
import org.osada.EquipmentLoadRecovery
import org.osada.GameHolder
import org.osada.ui.ConfirmCard
import org.osada.ui.byId
import org.w3c.dom.HTMLElement
import kotlin.js.Promise
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The equipment loader settles every load exactly once, as success or failure, and a superseded
 * load changes nothing (antipattern review 2026-10-16, finding 1: an HTTP 503 used to finish the
 * request without ever completing the load, leaving the loading screen up for ever).
 */
class EquipmentLoadFailureTest {
    /** A transport whose requests wait until the test answers them, in the order they were made. */
    private class HeldTransport : EquipmentFileTransport {
        val requests = mutableListOf<Pair<String, (EquipmentFetch) -> Unit>>()
        val cancelled = mutableListOf<String>()

        override fun fetch(
            path: String,
            settle: (EquipmentFetch) -> Unit,
        ): () -> Unit {
            requests += path to settle
            return { cancelled += path }
        }

        fun countryRequests() = requests.filterNot { it.first.endsWith("equipment-index.json") }

        fun answer(
            index: Int,
            result: EquipmentFetch,
        ) = countryRequests()[index].second(result)
    }

    private val player = Player().apply { country = 13 }
    private var completions = 0
    private val failures = mutableListOf<EquipmentLoadFailure>()
    private val onComplete: () -> Unit = { completions++ }
    private val onFailure: (EquipmentLoadFailure) -> Unit = { failures += it }

    @BeforeTest
    fun setUp() {
        EquipmentCountryIndex.resetForTest()
        EquipmentCountryIndex.installForTest(listOf(listOf(14, 1, 10)))
        Equipment.resetEquipment()
        completions = 0
        failures.clear()
    }

    @AfterTest
    fun tearDown() {
        Equipment.cancelEquipmentLoad()
        ConfirmCard.close()
        EquipmentTestTransport.restoreDefault()
        EquipmentCountryIndex.resetForTest()
        Equipment.resetEquipment()
    }

    private fun installAnswering(answer: (path: String, attempt: Int) -> EquipmentFetch): MutableMap<String, Int> {
        val attempts = mutableMapOf<String, Int>()
        Equipment.asyncLoad = false
        Equipment.transport =
            EquipmentFileTransport { path, settle ->
                val attempt = (attempts[path] ?: 0) + 1
                attempts[path] = attempt
                settle(answer(path, attempt))
                return@EquipmentFileTransport {}
            }
        return attempts
    }

    @Test
    fun aFailedFileIsRetriedOnceThenTheLoadFails() {
        val attempts =
            installAnswering { path, _ ->
                if (path.endsWith("-14.json")) EquipmentFetch.Failed("HTTP 503") else EquipmentFetch.Loaded(EMPTY)
            }

        Equipment.addPlayersEquipment(listOf(player), emptySet(), onFailure, onComplete)

        assertEquals(0, completions, "a load with a file missing is not a successful load")
        assertEquals(1, failures.size, "the failure is reported exactly once")
        assertEquals(listOf(14), failures.single().files)
        assertEquals("HTTP 503", failures.single().reason)
        assertEquals(2, attempts.entries.single { it.key.endsWith("-14.json") }.value, "one automatic retry")
    }

    @Test
    fun aSupportNationTheIndexHasNoFileForIsNotFetched() {
        // bn5s04 and 15 other scenarios author `flag="362"`; a restore adds that flag as a support
        // nation, and file 362 does not exist. The index lists only file 14 here.
        val restored =
            Player().apply {
                country = 13
                supportCountries.add(362)
            }
        val attempts = installAnswering { _, _ -> EquipmentFetch.Loaded(EMPTY) }

        Equipment.addPlayersEquipment(listOf(restored), emptySet(), onFailure, onComplete)

        assertEquals(1, completions, "a nation with no equipment of its own does not fail the load")
        assertTrue(failures.isEmpty())
        assertFalse(attempts.keys.any { it.endsWith("-362.json") }, "the absent file is never requested")
        assertTrue(attempts.keys.any { it.endsWith("-14.json") }, "the player's own country still is")
    }

    @Test
    fun aSecondAttemptThatSucceedsCompletesTheLoad() {
        installAnswering { path, attempt ->
            val firstTryOfFile14 = path.endsWith("-14.json") && attempt == 1
            if (firstTryOfFile14) EquipmentFetch.Failed("timed out") else EquipmentFetch.Loaded(EMPTY)
        }

        Equipment.addPlayersEquipment(listOf(player), emptySet(), onFailure, onComplete)

        assertEquals(1, completions)
        assertTrue(failures.isEmpty())
    }

    @Test
    fun malformedJsonFailsTheLoadAndLeavesNothingBehind() {
        installAnswering { path, _ ->
            if (path.endsWith("-14.json")) EquipmentFetch.Loaded(TRUNCATED) else EquipmentFetch.Loaded(INDEXED)
        }

        Equipment.addPlayersEquipment(listOf(player), emptySet(), onFailure, onComplete)

        assertEquals(0, completions)
        assertEquals(1, failures.size)
        assertTrue(failures.single().reason.startsWith("malformed"), failures.single().reason)
        assertTrue(Equipment.equipmentIndexes.isEmpty(), "a failed load clears what the good files had stored")
    }

    @Test
    fun aFileWhoseRecordsCannotBeBuiltStoresNoneOfThem() {
        // `units` holds an entry but `parsehints` is missing, so building the record throws.
        installAnswering { _, _ -> EquipmentFetch.Loaded("{\"indexes\": {\"a\": 1}, \"units\": {\"5\": [1]}}") }

        Equipment.addPlayersEquipment(listOf(player), emptySet(), onFailure, onComplete)

        assertEquals(1, failures.size)
        assertNull(Equipment.getEquipment(5))
        assertTrue(Equipment.equipmentIndexes.isEmpty())
    }

    @Test
    fun aCancelledLoadIgnoresItsLateResponseBeforeTouchingTheTables() {
        val transport = HeldTransport()
        Equipment.transport = transport
        Equipment.addPlayersEquipment(listOf(player), emptySet(), onFailure, onComplete)
        assertEquals(2, transport.countryRequests().size, "the universal file and the player's own")

        Equipment.cancelEquipmentLoad()
        assertEquals(2, transport.cancelled.size, "both requests were aborted")
        transport.answer(0, EquipmentFetch.Loaded(INDEXED))
        transport.answer(1, EquipmentFetch.Failed("HTTP 503"))

        assertTrue(Equipment.equipmentIndexes.isEmpty(), "the stale response stored nothing")
        assertEquals(0, completions)
        assertTrue(failures.isEmpty(), "a cancelled load reports nothing either way")
    }

    @Test
    fun aSupersededLoadNeverCompletesIntoTheNextOne() {
        val transport = HeldTransport()
        Equipment.transport = transport
        var firstCompleted = false
        Equipment.addPlayersEquipment(listOf(player), emptySet(), onFailure) { firstCompleted = true }
        Equipment.addPlayersEquipment(listOf(player), emptySet(), onFailure, onComplete)

        // The first load's two requests, then the second's.
        transport.answer(0, EquipmentFetch.Loaded(INDEXED))
        transport.answer(1, EquipmentFetch.Loaded(INDEXED))
        assertFalse(firstCompleted)
        assertTrue(Equipment.equipmentIndexes.isEmpty())

        transport.answer(2, EquipmentFetch.Loaded(EMPTY))
        transport.answer(3, EquipmentFetch.Loaded(EMPTY))
        assertEquals(1, completions, "only the current load completes")
        assertTrue(failures.isEmpty())
    }

    /** The browser transport's asynchronous branch, against a real request the Karma host answers 404. */
    @Test
    fun theBrowserTransportReportsAnHttpFailure(): Promise<Unit> {
        Equipment.asyncLoad = true
        return Promise { resolve, reject ->
            XhrEquipmentTransport.fetch("resources/equipment/not-served-${kotlin.js.Date.now()}.json") { result ->
                try {
                    assertTrue(result is EquipmentFetch.Failed, "a 404 is a failure, not an empty file")
                    resolve(Unit)
                } catch (e: Throwable) {
                    reject(e)
                }
            }
        }.then { Equipment.asyncLoad = false }
    }

    @Test
    fun theFailurePromptRetriesTheSameLoadIntoTheSameContinuation() {
        ensureMainBody()
        var failNext = true
        installAnswering { _, _ ->
            if (failNext) EquipmentFetch.Failed("network error") else EquipmentFetch.Loaded(EMPTY)
        }

        EquipmentLoadRecovery.load(listOf(player), emptySet(), onComplete)
        assertTrue(ConfirmCard.isOpen(), "the player is asked instead of left on the loading screen")
        assertEquals(0, completions)

        failNext = false
        (document.querySelector(".osadaConfirmBoxConfirm") as HTMLElement).click()

        assertFalse(ConfirmCard.isOpen())
        assertEquals(1, completions, "Retry continues into the load's own continuation")
    }

    @Test
    fun backToMenuAbandonsTheLoad() {
        ensureMainBody()
        val previousGame = GameHolder.instance
        GameHolder.instance = null
        try {
            installAnswering { _, _ -> EquipmentFetch.Failed("network error") }
            EquipmentLoadRecovery.load(listOf(player), emptySet(), onComplete)
            assertTrue(ConfirmCard.isOpen())

            ConfirmCard.cancel()

            assertFalse(ConfirmCard.isOpen())
            assertEquals(0, completions)
        } finally {
            GameHolder.instance = previousGame
        }
    }

    private fun ensureMainBody() {
        if (byId("mainbody") != null) return
        val container = document.createElement("div") as HTMLElement
        container.id = "mainbody"
        document.body?.appendChild(container)
    }

    private companion object {
        const val EMPTY = EquipmentTestTransport.EMPTY_FILE
        const val TRUNCATED = """{"indexes": {"a": 1}, "units": """
        const val INDEXED = """{"indexes":{"a":1},"units":{},"parsehints":[]}"""
    }
}
