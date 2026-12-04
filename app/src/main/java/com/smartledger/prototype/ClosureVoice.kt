package com.smartledger.prototype

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import androidx.annotation.RawRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

@Composable
internal fun rememberClosureVoice(): ClosureVoicePlayer {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val voice = remember(context) { ClosureVoicePlayer(context) }
    DisposableEffect(lifecycle, voice) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) voice.stop()
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            voice.stop()
        }
    }
    return voice
}

internal class ClosureVoicePlayer(private val context: Context) {
    private var player: MediaPlayer? = null
    private var completion: (() -> Unit)? = null

    fun play(@RawRes resource: Int, onFinished: () -> Unit = {}) {
        stop()
        completion = onFinished
        try {
            val attributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            val clip = MediaPlayer.create(context, resource, attributes, 0)
            if (clip == null) {
                stop()
                return
            }
            player = clip
            clip.setOnCompletionListener { if (player === it) stop() }
            clip.setOnErrorListener { source, _, _ ->
                if (player === source) stop()
                true
            }
            clip.start()
        } catch (_: RuntimeException) {
            stop()
        }
    }

    fun stop() {
        val clip = player
        val onFinished = completion
        player = null
        completion = null
        clip?.release()
        onFinished?.invoke()
    }
}

internal object ExpenseVoice {
    private var voice: ClosureVoicePlayer? = null

    fun play(context: Context, entry: LedgerEntry) {
        if (entry.type != "EXPENSE" || entry.source == "SIMULATED") return
        if (defaultEntertainmentExpenseCategories.none { it.name == entry.category }) return
        val player = voice ?: ClosureVoicePlayer(context.applicationContext).also { voice = it }
        player.play(R.raw.voice_expense)
    }
}
