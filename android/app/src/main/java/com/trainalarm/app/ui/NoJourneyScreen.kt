package com.trainalarm.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.trainalarm.app.theme.Anton
import com.trainalarm.app.theme.LocalColors

/** The Journey tab when nothing is running. */
@Composable
fun NoJourneyScreen(onGoToPlan: () -> Unit) {
    NoticeCard("No journey running", "Pick a train on the Plan tab to start tracking.", "Go to Plan", onGoToPlan)
}

/** The Plan tab while a journey exists. */
@Composable
fun JourneyRunningScreen(onGoToJourney: () -> Unit) {
    NoticeCard("Journey in progress", "Open the Journey tab to see it or to stop tracking.", "Go to Journey", onGoToJourney)
}

@Composable
internal fun NoticeCard(title: String, body: String, button: String, onClick: () -> Unit) {
    val c = LocalColors.current
    Column(Modifier.fillMaxSize().background(c.bg).padding(18.dp)) {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(c.surface).padding(18.dp), Arrangement.spacedBy(10.dp)) {
            Text(title.uppercase(), fontFamily = Anton, fontSize = 30.sp, color = c.head)
            Text(body, fontSize = 13.sp, color = c.text)
            BigButton(button, onClick, style = ButtonStyle.GHOST)
        }
    }
}
