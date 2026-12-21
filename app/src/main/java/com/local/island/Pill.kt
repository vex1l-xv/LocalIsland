package com.local.island

import android.os.SystemClock
import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import kotlinx.coroutines.delay
import kotlin.math.abs

@Composable
fun Pill() = MaterialExpressiveTheme(
    colorScheme = darkColorScheme(), motionScheme = MotionScheme.expressive()
) {
    val motion = MaterialTheme.motionScheme
    Island.spatial = motion.defaultSpatialSpec()
    val size = motion.defaultSpatialSpec<IntSize>()
    val fade = motion.defaultEffectsSpec<Float>()
    val color by animateColorAsState(
        if (Island.expanded) Color(0xFF1C1B1F) else Color.Black, motion.defaultEffectsSpec(), label = "bg")

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        AnimatedContent(
            targetState = Island.item to Island.expanded,
            contentKey = { it.first?.key to it.second },
            transitionSpec = {
                (fadeIn(fade) togetherWith fadeOut(fade)).using(SizeTransform { _, _ -> size })
            },
            contentAlignment = Alignment.TopCenter,
            modifier = Modifier.graphicsLayer {
                translationX = Island.swipe.value
                alpha = (1f - abs(translationX) / 360.dp.toPx()).coerceIn(0f, 1f)
            }.clip(RoundedCornerShape(32.dp)).background(color),
            label = "pill"
        ) { (item, open) ->
            if (item == null) Spacer(Modifier.size(0.dp))
            else Box(
                if (open) Modifier.size(360.dp, 176.dp).padding(16.dp)
                else Modifier.size(item.w.dp, item.h.dp).padding(horizontal = 14.dp),
                contentAlignment = Alignment.Center
            ) {
                when (item) {
                    is Item.Msg -> Lines(item.title, item.body)
                    is Item.Note -> Lines(item.title, item.body)
                    is Item.Timer -> {
                        val left by produceState(0L, item) {
                            while (true) {
                                value = (item.end - SystemClock.elapsedRealtime() + 999) / 1000
                                delay(250)
                            }
                        }
                        Lines("Timer", "%d:%02d".format(left / 60, left % 60))
                    }
                    is Item.Media -> if (open) Player(item) else Row(
                        Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically
                    ) { Art(item, 30); Equalizer(item.playing) }
                }
            }
        }
    }
}

@Composable
private fun Lines(a: String, b: String) = Column(horizontalAlignment = Alignment.CenterHorizontally) {
    Text(a, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis,
        style = MaterialTheme.typography.labelLarge)
    Text(b, color = Color.LightGray, maxLines = 1, overflow = TextOverflow.Ellipsis,
        style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun Art(m: Item.Media, s: Int) {
    val mod = Modifier.size(s.dp).clip(RoundedCornerShape(8.dp))
    m.art?.let { Image(it.asImageBitmap(), null, mod) } ?: Box(mod.background(Color.DarkGray))
}

@Composable
private fun Equalizer(playing: Boolean) {
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(playing) { while (playing) { delay(180); tick++ } }
    Row(Modifier.height(24.dp), Arrangement.spacedBy(3.dp), Alignment.CenterVertically) {
        repeat(4) { i ->
            val h by animateFloatAsState(
                if (playing) 6f + (tick * (i + 3) * 7) % 18 else 5f,
                MaterialTheme.motionScheme.fastEffectsSpec(), label = "eq")
            Box(Modifier.size(3.dp, h.dp).background(MaterialTheme.colorScheme.primary))
        }
    }
}

@Composable
private fun Player(m: Item.Media) = Column(
    Modifier.fillMaxSize(), Arrangement.SpaceBetween
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Art(m, 56); Spacer(Modifier.width(12.dp))
        Box(Modifier.weight(1f)) { Lines(m.title, m.artist) }
        Equalizer(m.playing)
    }
    val progress by produceState(0f, m) {
        val length = m.c.metadata?.getLong(android.media.MediaMetadata.METADATA_KEY_DURATION) ?: 0L
        while (length > 0) {
            m.c.playbackState?.let {
                val moved = if (m.playing)
                    ((SystemClock.elapsedRealtime() - it.lastPositionUpdateTime) * it.playbackSpeed).toLong() else 0L
                value = ((it.position + moved).toFloat() / length).coerceIn(0f, 1f)
            }
            delay(500)
        }
    }
    val shown by animateFloatAsState(progress, MaterialTheme.motionScheme.slowEffectsSpec(), label = "p")
    LinearProgressIndicator({ shown }, Modifier.fillMaxWidth())
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceEvenly) {
        TextButton({ m.c.transportControls.skipToPrevious() }) { Text("Prev") }
        FilledTonalButton({
            if (m.playing) m.c.transportControls.pause() else m.c.transportControls.play()
        }) { Text(if (m.playing) "Pause" else "Play") }
        TextButton({ m.c.transportControls.skipToNext() }) { Text("Next") }
    }
}
