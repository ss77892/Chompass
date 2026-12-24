package app.chompass.wear

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Messages between the watch and the phone. This file is compiled into both
 * apps. The watch only captures speech and shows results; AI keys, analysis
 * and the diary stay on the phone.
 */
object WearProtocol {
    /** Advertised by the phone app (res/values/wear.xml). */
    const val PHONE_CAPABILITY = "chompass_phone_food_log"

    const val PATH_ANALYZE = "/chompass/food/analyze"
    const val PATH_ANALYZED = "/chompass/food/analyzed"
    const val PATH_SAVE = "/chompass/food/save"
    const val PATH_SAVED = "/chompass/food/saved"

    /** Lenient so a newer phone app can talk to an older watch app. */
    val json = Json { ignoreUnknownKeys = true }

    inline fun <reified T> encode(value: T): ByteArray = json.encodeToString(value).encodeToByteArray()

    inline fun <reified T> decode(bytes: ByteArray): T? =
        runCatching { json.decodeFromString<T>(bytes.decodeToString()) }.getOrNull()
}

/** Watch to phone. [id] identifies the meal in every later message and becomes its diary id. */
@Serializable
data class AnalyzeRequest(val id: String, val text: String)

/** Phone to watch: an estimate to confirm, or [error] in the phone app's language. */
@Serializable
data class AnalyzeReply(
    val id: String,
    val name: String = "",
    /** Formatted in the user's unit, e.g. "450 kcal". */
    val energy: String = "",
    val proteinGrams: Int = 0,
    val carbsGrams: Int = 0,
    val fatGrams: Int = 0,
    val error: String? = null,
)

/** Watch to phone: the user confirmed the estimate. */
@Serializable
data class SaveRequest(val id: String)

@Serializable
data class SaveReply(val id: String, val saved: Boolean)
