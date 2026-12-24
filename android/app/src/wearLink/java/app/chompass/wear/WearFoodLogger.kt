package app.chompass.wear

import app.chompass.data.AnalysisQueueStore
import app.chompass.data.FoodRepository
import app.chompass.data.PreferencesStore
import app.chompass.models.FoodSource
import app.chompass.models.QueueStatus
import app.chompass.models.QueuedAnalysis
import app.chompass.services.ai.FoodAnalysis
import app.chompass.services.ai.toFoodEntry
import kotlinx.coroutines.flow.first
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/**
 * Logs food spoken on the watch. Each request goes through the analysis queue
 * before any AI call, so a failed or unanswered one can still be run or
 * re-logged from the phone's queue sheet.
 */
class WearFoodLogger(
    private val prefs: PreferencesStore,
    private val foodRepository: FoodRepository,
    private val queue: AnalysisQueueStore,
    private val analyzeText: suspend (String) -> FoodAnalysis,
) {
    suspend fun enqueue(id: UUID, text: String, now: Instant = Instant.now()) {
        // A redelivered message must not reset a finished analysis.
        if (queue.item(id) != null) return
        queue.upsert(
            QueuedAnalysis(
                id = id,
                createdAt = now,
                targetDate = now.atZone(ZoneId.systemDefault()).toLocalDate(),
                note = text,
                source = FoodSource.TEXT_INPUT,
            )
        )
    }

    /** Returns the estimate; on failure the entry stays runnable on the phone and the error is rethrown. */
    suspend fun analyze(id: UUID, describeError: (Exception) -> String): FoodAnalysis {
        val item = checkNotNull(queue.item(id)) { "Unknown watch request" }
        item.result?.takeIf { item.status == QueueStatus.DONE }?.let { return it }
        return try {
            analyzeText(item.note.orEmpty()).also { queue.markDone(id, it) }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            queue.markFailed(id, describeError(e))
            throw e
        }
    }

    /**
     * Writes the confirmed estimate to the diary at the time it was spoken.
     * The request id is the entry id, so a repeated save cannot log it twice.
     */
    suspend fun save(id: UUID): Boolean {
        val item = queue.item(id) ?: return false
        val analysis = item.result ?: return false
        val time = item.createdAt.atZone(ZoneId.systemDefault()).toLocalTime()
        // Same identity rules as a reviewed analysis on the phone (#98).
        val name = foodRepository.savedOrDisambiguatedName(analysis.name, barcode = null)
        val template = foodRepository.savedTemplateFor(name, barcode = null)
        val entry = analysis
            .toFoodEntry(item.source, prefs.mealCatalog.first().mealIdAt(time))
            .copy(id = id, name = name, timestamp = item.createdAt, customNote = analysis.customNote)
        foodRepository.addEntry(entry)
        foodRepository.refreshFavoriteOnMerge(template, entry)
        return true
    }
}
