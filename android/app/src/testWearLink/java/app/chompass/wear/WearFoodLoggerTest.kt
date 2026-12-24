package app.chompass.wear

import app.chompass.data.AnalysisQueueStore
import app.chompass.data.FoodRepository
import app.chompass.data.FreshDataStoreRule
import app.chompass.data.PreferencesStore
import app.chompass.models.QueueStatus
import app.chompass.services.ai.AiError
import app.chompass.services.ai.FoodAnalysis
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class WearFoodLoggerTest {
    @get:Rule val freshDataStore = FreshDataStoreRule()

    @get:Rule val folder = TemporaryFolder()

    private val prefs by lazy { PreferencesStore(RuntimeEnvironment.getApplication()) }
    private val queue by lazy { AnalysisQueueStore(folder.root) }
    private val spokenAt = Instant.now().minus(5, ChronoUnit.MINUTES).truncatedTo(ChronoUnit.MILLIS)
    private val id = UUID.randomUUID()
    private var aiCalls = 0

    private fun logger(failure: Exception? = null) =
        WearFoodLogger(prefs, FoodRepository(prefs), queue) { text ->
            aiCalls++
            failure?.let { throw it }
            FoodAnalysis(text, calories = 450, protein = 20.0, carbs = 50.0, fat = 15.0, servingSizeGrams = 300.0)
        }

    @Test
    fun `nothing reaches the diary until the watch confirms`() = runBlocking {
        val logger = logger()
        logger.enqueue(id, "Oatmeal", spokenAt)
        logger.analyze(id) { "" }
        assertTrue(prefs.foodEntries.first().isEmpty())

        assertTrue(logger.save(id))
        val entry = prefs.foodEntries.first().single()
        assertEquals(id, entry.id)
        assertEquals("Oatmeal", entry.name)
        assertEquals(450, entry.calories)
        assertEquals(spokenAt, entry.timestamp)
    }

    @Test
    fun `repeated messages neither re-run the AI nor log twice`() = runBlocking {
        val logger = logger()
        repeat(2) {
            logger.enqueue(id, "Oatmeal", spokenAt)
            logger.analyze(id) { "" }
        }
        repeat(2) { assertTrue(logger.save(id)) }
        assertEquals(1, aiCalls)
        assertEquals("Oatmeal", prefs.foodEntries.first().single().name)
    }

    @Test
    fun `a failed analysis stays runnable on the phone and cannot be saved`() = runBlocking {
        val logger = logger(AiError.Timeout)
        logger.enqueue(id, "Oatmeal", spokenAt)
        assertTrue(runCatching { logger.analyze(id) { "timed out" } }.exceptionOrNull() is AiError.Timeout)

        val item = queue.item(id)!!
        assertEquals(QueueStatus.PENDING, item.status)
        assertEquals("Oatmeal", item.note)
        assertEquals("timed out", item.error)
        assertFalse(logger.save(id))
        assertTrue(prefs.foodEntries.first().isEmpty())
    }

    @Test
    fun `protocol tolerates unknown fields and rejects garbage`() {
        val request = AnalyzeRequest(id.toString(), "два яйца")
        assertEquals(request, WearProtocol.decode<AnalyzeRequest>(WearProtocol.encode(request)))
        assertEquals(SaveRequest("1"), WearProtocol.decode<SaveRequest>("""{"id":"1","new":2}""".encodeToByteArray()))
        assertNull(WearProtocol.decode<SaveRequest>("nope".encodeToByteArray()))
    }
}
