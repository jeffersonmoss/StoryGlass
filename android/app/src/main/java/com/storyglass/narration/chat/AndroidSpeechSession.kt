package com.storyglass.narration.chat

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Build
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.util.Locale
import kotlinx.coroutines.delay

/** One bounded recognition attempt. No implementation may restart itself. */
interface SpeechSession {
    fun start()
    fun stop()
    fun cancel()
    fun destroy()
}

/** Longest single utterance StoryGlass will hold the microphone open for. */
const val ASK_VOICE_WATCHDOG_MS = 60_000L

/** Maximum wait for Android to return a final result after the user explicitly stops listening. */
const val ASK_VOICE_FINALIZATION_TIMEOUT_MS = 5_000L

/** Silence that ends one utterance, per the platform recognizer contract. */
const val ASK_VOICE_COMPLETE_SILENCE_MS = 1_500L

/**
 * Android [SpeechRecognizer] adapter. Created lazily on the main thread, destroyed by the caller's
 * DisposableEffect, and deliberately silent on `onEndOfSpeech` so recognition never restarts itself.
 */
class AndroidSpeechSession(
    private val context: Context,
    private val emit: (AskVoiceEvent) -> Unit
) : SpeechSession {
    private var recognizer: SpeechRecognizer? = null
    private var listening = false

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) = emit(AskVoiceEvent.RecognizerReady)
        override fun onBeginningOfSpeech() = Unit
        override fun onRmsChanged(rmsdB: Float) = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() = Unit // never restarts; the reducer owns what happens next
        override fun onError(error: Int) {
            listening = false
            emit(AskVoiceEvent.Failed(recognizerFailure(error)))
        }
        override fun onResults(results: Bundle?) {
            listening = false
            emit(AskVoiceEvent.Final(firstResult(results)))
        }
        override fun onPartialResults(partialResults: Bundle?) =
            emit(AskVoiceEvent.Partial(firstResult(partialResults)))
        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    override fun start() {
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            emit(AskVoiceEvent.Failed(AskVoiceFailure.OTHER))
            return
        }
        val active = recognizer ?: runCatching {
            if (Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) {
                SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            } else {
                SpeechRecognizer.createSpeechRecognizer(context)
            }
        }
            .getOrNull()?.also { it.setRecognitionListener(listener); recognizer = it }
        if (active == null) {
            emit(AskVoiceEvent.Failed(AskVoiceFailure.OTHER))
            return
        }
        listening = true
        runCatching { active.startListening(recognitionIntent()) }
            .onFailure { listening = false; emit(AskVoiceEvent.Failed(AskVoiceFailure.OTHER)) }
    }

    override fun stop() {
        if (!listening) return
        runCatching { recognizer?.stopListening() }
    }

    override fun cancel() {
        listening = false
        runCatching { recognizer?.cancel() }
    }

    override fun destroy() {
        listening = false
        runCatching { recognizer?.destroy() }
        recognizer = null
    }

    private fun recognitionIntent(): Intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, ASK_VOICE_COMPLETE_SILENCE_MS)
        putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
    }

    private fun firstResult(results: Bundle?): String =
        results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
}

internal fun recognizerFailure(error: Int): AskVoiceFailure = when (error) {
    SpeechRecognizer.ERROR_NO_MATCH -> AskVoiceFailure.NO_MATCH
    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> AskVoiceFailure.SPEECH_TIMEOUT
    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> AskVoiceFailure.PERMISSION
    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> AskVoiceFailure.NETWORK
    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> AskVoiceFailure.BUSY
    SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ->
        AskVoiceFailure.LANGUAGE_UNSUPPORTED
    else -> AskVoiceFailure.OTHER
}

/**
 * Holds the reducer and performs its effects. All dispatches arrive on the main thread: taps from
 * Compose, recognition callbacks from [SpeechRecognizer], lifecycle and watchdog from effects.
 */
@Stable
internal class AskVoiceController(
    val recognizerAvailable: Boolean,
    private val newSession: ((AskVoiceEvent) -> Unit) -> SpeechSession
) {
    var model by mutableStateOf(AskVoiceModel())
        private set

    internal var requestInFlight = false
    internal var permissionGranted = false
    internal var onStatus: (String) -> Unit = {}
    internal var onSubmit: (String) -> Unit = {}
    internal var onRequestPermission: () -> Unit = {}
    internal var onHaptic: (Boolean) -> Unit = {}

    private var session: SpeechSession? = null

    val state: AskVoiceState get() = model.state
    val partial: String get() = model.partial
    val recognizing: Boolean get() = state == AskVoiceState.STARTING ||
        state == AskVoiceState.LISTENING || state == AskVoiceState.FINALIZING

    fun backgroundTap() = dispatch(AskVoiceEvent.BackgroundTap)
    fun micPressed() = dispatch(AskVoiceEvent.MicPressed)
    fun cancel() = dispatch(AskVoiceEvent.Cancelled)
    fun submitFinished() = dispatch(AskVoiceEvent.SubmitFinished)
    fun permissionResult(granted: Boolean, permanent: Boolean) =
        dispatch(if (granted) AskVoiceEvent.PermissionGranted else AskVoiceEvent.PermissionDenied(permanent))

    fun dispatch(event: AskVoiceEvent) {
        val transition = AskVoiceMachine.reduce(
            model, event, AskVoiceEnvironment(recognizerAvailable, permissionGranted, requestInFlight)
        )
        model = transition.model
        transition.effects.forEach(::perform)
    }

    private fun perform(effect: AskVoiceEffect) = when (effect) {
        AskVoiceEffect.RequestPermission -> onRequestPermission()
        AskVoiceEffect.StartListening -> session().start()
        AskVoiceEffect.StopListening -> session?.stop() ?: Unit
        AskVoiceEffect.CancelListening -> session?.cancel() ?: Unit
        AskVoiceEffect.StartHaptic -> onHaptic(true)
        AskVoiceEffect.StopHaptic -> onHaptic(false)
        is AskVoiceEffect.Submit -> onSubmit(effect.text)
        is AskVoiceEffect.Status -> onStatus(effect.message)
    }

    private fun session(): SpeechSession = session ?: newSession(::dispatch).also { session = it }

    fun release() {
        session?.destroy()
        session = null
    }
}

/**
 * Wires the bounded dictation contract to Android: permission is requested only from a user action,
 * the recognizer is released on dispose, a stop cancels recognition, and a watchdog bounds one
 * utterance to [ASK_VOICE_WATCHDOG_MS].
 */
@Composable
internal fun rememberAskVoiceController(
    requestInFlight: Boolean,
    onStatus: (String) -> Unit,
    onSubmit: (String) -> Unit
): AskVoiceController {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val available = remember(context) {
        runCatching { SpeechRecognizer.isRecognitionAvailable(context) }.getOrDefault(false)
    }
    val controller = remember(context, available) {
        val application = context.applicationContext
        AskVoiceController(available) { emit -> AndroidSpeechSession(application, emit) }
            .apply { permissionGranted = application.hasRecordAudioPermission() }
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        controller.permissionGranted = granted
        val activity = context.findActivity()
        val permanent = !granted &&
            activity?.shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO) == false
        controller.permissionResult(granted, permanent)
    }

    controller.requestInFlight = requestInFlight
    controller.onStatus = onStatus
    controller.onSubmit = onSubmit
    controller.onRequestPermission = { launcher.launch(Manifest.permission.RECORD_AUDIO) }
    controller.onHaptic = { start ->
        haptics.performHapticFeedback(
            if (start) HapticFeedbackType.LongPress else HapticFeedbackType.TextHandleMove
        )
    }

    DisposableEffect(lifecycleOwner, controller) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> controller.permissionGranted = context.hasRecordAudioPermission()
                Lifecycle.Event.ON_STOP -> controller.cancel()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            controller.cancel()
            controller.release()
        }
    }

    LaunchedEffect(controller, controller.state) {
        when (controller.state) {
            AskVoiceState.STARTING, AskVoiceState.LISTENING -> {
                delay(ASK_VOICE_WATCHDOG_MS)
                controller.dispatch(AskVoiceEvent.Failed(AskVoiceFailure.SPEECH_TIMEOUT))
                onStatus(AskVoiceMessages.TIMED_OUT)
            }
            AskVoiceState.FINALIZING -> {
                delay(ASK_VOICE_FINALIZATION_TIMEOUT_MS)
                controller.dispatch(AskVoiceEvent.Failed(AskVoiceFailure.SPEECH_TIMEOUT))
            }
            else -> Unit
        }
    }

    BackHandler(enabled = controller.recognizing) { controller.cancel() }
    return controller
}

internal fun Context.hasRecordAudioPermission(): Boolean =
    checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

internal tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
