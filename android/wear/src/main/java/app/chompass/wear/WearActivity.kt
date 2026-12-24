package app.chompass.wear

import android.app.Activity
import android.app.RemoteInput
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.speech.RecognizerIntent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.ScalingLazyListScope
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.CircularProgressIndicator
import androidx.wear.compose.material3.ColorScheme
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import androidx.wear.input.RemoteInputIntentHelper

class WearActivity : ComponentActivity() {
    private val viewModel: WearViewModel by viewModels()

    private val speech = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
                ?.let(viewModel::submit)
        }
    }

    private val textInput = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        result.data?.let(RemoteInput::getResultsFromIntent)?.getCharSequence(INPUT_KEY)
            ?.let { viewModel.submit(it.toString()) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { WearApp(viewModel, onSpeak = ::speak) }
        // Opening the app or the tile means "log food": listen right away.
        if (savedInstanceState == null) speak()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Never drop an estimate that is still in progress or awaiting confirmation.
        val state = viewModel.state.value
        if (state is WearUiState.Ready || state is WearUiState.Saved) speak()
    }

    private fun speak() {
        viewModel.reset()
        val prompt = getString(R.string.speak_prompt)
        try {
            speech.launch(
                Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(RecognizerIntent.EXTRA_PROMPT, prompt)
            )
        } catch (_: ActivityNotFoundException) {
            // No speech screen: the system text input also offers dictation.
            val intent = RemoteInputIntentHelper.createActionRemoteInputIntent()
            RemoteInputIntentHelper.putRemoteInputsExtra(
                intent,
                listOf(RemoteInput.Builder(INPUT_KEY).setLabel(prompt).build()),
            )
            try {
                textInput.launch(intent)
            } catch (_: ActivityNotFoundException) {
                viewModel.voiceUnavailable()
            }
        }
    }

    private companion object {
        const val INPUT_KEY = "food"
    }
}

// Chompass brand palette (phone: ui/theme/BrandPalette.kt).
private val WearColors = ColorScheme(
    primary = Color(0xFFFFB994),
    primaryDim = Color(0xFFFF9A6C),
    onPrimary = Color(0xFF3D1608),
)

@Composable
private fun WearApp(viewModel: WearViewModel, onSpeak: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val haptics = LocalHapticFeedback.current
    LaunchedEffect(state) {
        when (state) {
            is WearUiState.Review, is WearUiState.Saved -> haptics.performHapticFeedback(HapticFeedbackType.Confirm)
            is WearUiState.Failed -> haptics.performHapticFeedback(HapticFeedbackType.Reject)
            else -> Unit
        }
    }
    MaterialTheme(colorScheme = WearColors) {
        AppScaffold {
            when (val s = state) {
                WearUiState.Ready -> Page {
                    item { Title(stringResource(R.string.speak_prompt)) }
                    item { SpeakButton(stringResource(R.string.speak), onSpeak) }
                }
                is WearUiState.Estimating -> Working(stringResource(R.string.estimating), s.request.text)
                is WearUiState.Saving -> Working(stringResource(R.string.saving), s.reply.name)
                is WearUiState.Review -> Page {
                    item { Title(s.reply.name) }
                    item { Text(s.reply.energy, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary) }
                    item { Body(stringResource(R.string.macros, s.reply.proteinGrams, s.reply.carbsGrams, s.reply.fatGrams)) }
                    item { PrimaryButton(stringResource(R.string.save)) { viewModel.save(s.reply) } }
                    item { SecondaryButton(stringResource(R.string.discard), viewModel::reset) }
                }
                is WearUiState.Saved -> Page {
                    item { Title(stringResource(R.string.saved)) }
                    item { Body("${s.reply.name}\n${s.reply.energy}") }
                    item { SpeakButton(stringResource(R.string.log_another), onSpeak) }
                }
                is WearUiState.Failed -> Page {
                    item { Body(s.text ?: stringResource(s.message)) }
                    s.retry?.let { retry ->
                        item { PrimaryButton(stringResource(R.string.retry)) { viewModel.retry(retry) } }
                    }
                    item { SecondaryButton(stringResource(R.string.cancel), viewModel::reset) }
                }
            }
        }
    }
}

@Composable
private fun Page(content: ScalingLazyListScope.() -> Unit) {
    val listState = rememberScalingLazyListState(initialCenterItemIndex = 0)
    ScreenScaffold(scrollState = listState) { padding ->
        ScalingLazyColumn(
            state = listState,
            contentPadding = padding,
            modifier = Modifier.fillMaxSize(),
            content = content,
        )
    }
}

@Composable
private fun Working(label: String, detail: String) {
    KeepScreenOn()
    ScreenScaffold {
        Column(
            modifier = Modifier.fillMaxSize().padding(horizontal = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
        ) {
            CircularProgressIndicator()
            Title(label)
            Body(detail, maxLines = 3)
        }
    }
}

/** The answer returns to this screen, so it must not sleep while waiting. */
@Composable
private fun KeepScreenOn() {
    val window = androidx.activity.compose.LocalActivity.current?.window
    DisposableEffect(window) {
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
}

@Composable
private fun Title(text: String) =
    Text(text, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)

@Composable
private fun Body(text: String, maxLines: Int = Int.MAX_VALUE) = Text(
    text,
    style = MaterialTheme.typography.bodyMedium,
    textAlign = TextAlign.Center,
    maxLines = maxLines,
    overflow = TextOverflow.Ellipsis,
)

@Composable
private fun SpeakButton(label: String, onClick: () -> Unit) = Button(
    onClick = onClick,
    modifier = Modifier.fillMaxWidth(),
    icon = { Icon(painterResource(R.drawable.ic_mic), contentDescription = null) },
    label = { Text(label) },
)

@Composable
private fun PrimaryButton(label: String, onClick: () -> Unit) =
    Button(onClick = onClick, modifier = Modifier.fillMaxWidth(), label = { Text(label) })

@Composable
private fun SecondaryButton(label: String, onClick: () -> Unit) =
    FilledTonalButton(onClick = onClick, modifier = Modifier.fillMaxWidth(), label = { Text(label) })
