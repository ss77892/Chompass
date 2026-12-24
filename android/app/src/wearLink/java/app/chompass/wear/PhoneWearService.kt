package app.chompass.wear

import android.content.Context
import android.os.Build
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.chompass.AppContainer
import app.chompass.ChompassApp
import app.chompass.R
import app.chompass.models.EnergyFormat
import app.chompass.models.EnergyUnit
import app.chompass.models.LocaleFormat
import app.chompass.services.ai.AiError
import app.chompass.services.ai.FoodAnalysis
import app.chompass.utils.LocaleHelper
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import java.util.UUID
import kotlin.math.roundToInt

private const val TAG = "ChompassWear"

private fun Context.appContainer(): AppContainer = (applicationContext as ChompassApp).container

private fun AppContainer.wearFoodLogger() = WearFoodLogger(
    prefs = prefs,
    foodRepository = foodRepository,
    queue = analysisQueue,
    analyzeText = { foodAnalysis.analyzeText(it) },
)

private fun parseId(raw: String?): UUID? = runCatching { UUID.fromString(raw) }.getOrNull()

/** Receives watch messages, including when the phone app is closed. */
class PhoneWearService : WearableListenerService() {
    // Runs on the service's own background thread, so blocking is fine. The AI
    // call can outlive this service and therefore runs in WearAnalysisWorker.
    override fun onMessageReceived(event: MessageEvent) {
        when (event.path) {
            WearProtocol.PATH_ANALYZE -> {
                val request = WearProtocol.decode<AnalyzeRequest>(event.data) ?: return
                val id = parseId(request.id) ?: return
                val text = request.text.trim().ifEmpty { return }
                runBlocking { appContainer().wearFoodLogger().enqueue(id, text) }
                WearAnalysisWorker.enqueue(this, id, event.sourceNodeId)
            }
            WearProtocol.PATH_SAVE -> {
                val request = WearProtocol.decode<SaveRequest>(event.data) ?: return
                val id = parseId(request.id) ?: return
                runBlocking {
                    val saved = try {
                        appContainer().wearFoodLogger().save(id)
                    } catch (e: Exception) {
                        Log.w(TAG, "op=save failed type=${e.javaClass.simpleName}")
                        false
                    }
                    reply(event.sourceNodeId, WearProtocol.PATH_SAVED, WearProtocol.encode(SaveReply(request.id, saved)))
                }
            }
        }
    }
}

/** The watch may be out of range by now; the result is in the phone's queue either way. */
private suspend fun Context.reply(nodeId: String, path: String, payload: ByteArray) {
    try {
        Wearable.getMessageClient(this).sendMessage(nodeId, path, payload).await()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "op=reply path=$path failed type=${e.javaClass.simpleName}")
    }
}

class WearAnalysisWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val id = parseId(inputData.getString(KEY_ID)) ?: return Result.failure()
        val nodeId = inputData.getString(KEY_NODE) ?: return Result.failure()
        val container = applicationContext.appContainer()
        val reply = try {
            container.wearFoodLogger().analyze(id, ::describe).toReply(id, container)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "op=analyze failed type=${e.javaClass.simpleName}")
            AnalyzeReply(id = id.toString(), error = describe(e))
        }
        applicationContext.reply(nodeId, WearProtocol.PATH_ANALYZED, WearProtocol.encode(reply))
        return Result.success()
    }

    private fun describe(e: Exception): String {
        val ctx = LocaleHelper.wrapIfLegacy(applicationContext)
        return when {
            e is AiError && e.messageRes != 0 -> ctx.getString(e.messageRes, *e.formatArgs)
            e is AiError && e.message != null -> e.message!!
            else -> ctx.getString(R.string.ai_error_invalid_response)
        }
    }

    private suspend fun FoodAnalysis.toReply(id: UUID, container: AppContainer): AnalyzeReply {
        val ctx = LocaleHelper.wrapIfLegacy(applicationContext)
        val unit = EnergyUnit.fromStorage(container.prefs.energyUnit.first())
        val unitLabel = ctx.getString(if (unit == EnergyUnit.KJ) R.string.unit_kj else R.string.unit_kcal)
        return AnalyzeReply(
            id = id.toString(),
            name = name,
            energy = "${LocaleFormat.integer(EnergyFormat.quantity(calories, unit))} $unitLabel",
            proteinGrams = protein.roundToInt(),
            carbsGrams = carbs.roundToInt(),
            fatGrams = fat.roundToInt(),
        )
    }

    companion object {
        private const val KEY_ID = "id"
        private const val KEY_NODE = "node"

        fun enqueue(context: Context, id: UUID, nodeId: String) {
            val request = OneTimeWorkRequestBuilder<WearAnalysisWorker>()
                .setInputData(workDataOf(KEY_ID to id.toString(), KEY_NODE to nodeId))
                .apply {
                    // Before Android 12 expedited work needs a foreground notification;
                    // plain work starts promptly there because this process is awake.
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                    }
                }
                .build()
            // No network constraint: on-device AI works offline, and a cloud
            // failure should reach the watch now instead of waiting silently.
            WorkManager.getInstance(context)
                .enqueueUniqueWork("wear_analysis_$id", ExistingWorkPolicy.KEEP, request)
        }
    }
}
