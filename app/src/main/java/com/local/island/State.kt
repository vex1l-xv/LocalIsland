package com.local.island

import android.graphics.Bitmap
import android.media.session.MediaController
import androidx.compose.animation.core.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.AndroidUiDispatcher
import kotlinx.coroutines.*

sealed class Item(val key: String, val w: Int, val h: Int) {
    class Msg(val title: String, val body: String, val wifi: Boolean = false) : Item("msg$title$body", 280, 52)
    class Note(val id: String, val title: String, val body: String, val open: () -> Unit) : Item(id, 340, 68)
    class Media(val title: String, val artist: String, val art: Bitmap?, val playing: Boolean,
                val c: MediaController) : Item("media", 210, 44)
    class Timer(val end: Long) : Item("timer", 160, 44)
}

object Island {
    val scope = CoroutineScope(SupervisorJob() + AndroidUiDispatcher.Main)
    var transient by mutableStateOf<Item?>(null)
    var media by mutableStateOf<Item.Media?>(null)
    var timer by mutableStateOf<Item.Timer?>(null)
    var expanded by mutableStateOf(false)
    var hidden by mutableStateOf(false)
    val swipe = Animatable(0f)
    var spatial: FiniteAnimationSpec<Float> = spring()
    val item: Item? get() = if (expanded && media != null) media else transient ?: timer ?: media
    private var expiry: Job? = null
    private var timerJob: Job? = null

    fun show(i: Item) {
        expiry?.cancel()
        scope.launch { swipe.snapTo(0f) }
        transient = i
        expiry = scope.launch { delay(4000); transient = null }
    }

    fun startTimer(minutes: Int) {
        val ms = minutes * 60_000L
        timerJob?.cancel()
        timer = Item.Timer(android.os.SystemClock.elapsedRealtime() + ms)
        timerJob = scope.launch { delay(ms); timer = null; show(Item.Msg("Timer done", "$minutes min")) }
    }
}
