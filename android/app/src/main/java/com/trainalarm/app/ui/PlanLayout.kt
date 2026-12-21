package com.trainalarm.app.ui

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import java.time.Instant
import kotlinx.coroutines.delay

/** At least 48 x 48 dp to tap (the Android twin of iOS's 44 pt). */
fun Modifier.tapTarget(): Modifier = heightIn(min = 48.dp).widthIn(min = 48.dp)

/** True at large font scales, where side-by-side rows are stacked so nothing is truncated. */
@Composable
fun isLargeText(): Boolean = LocalDensity.current.fontScale >= 1.3f

/** The current time, refreshed every second, so cooldown captions and Track buttons re-enable on their own. */
@Composable
fun rememberTickingNow(): Instant {
    var now by remember { mutableStateOf(Instant.now()) }
    LaunchedEffect(Unit) { while (true) { delay(1000); now = Instant.now() } }
    return now
}
