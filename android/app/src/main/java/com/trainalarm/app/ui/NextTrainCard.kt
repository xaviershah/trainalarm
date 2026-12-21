package com.trainalarm.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.trainalarm.app.PlanOffer
import com.trainalarm.app.SessionModel
import com.trainalarm.app.StateCard
import com.trainalarm.app.planning.PlanText
import com.trainalarm.app.theme.LocalColors
import kotlinx.coroutines.launch

/** "Next train" between two legs of a followed plan. Shown on the Plan tab and on the ended screen. */
@Composable
fun NextTrainCard(model: SessionModel, offer: PlanOffer) {
    val c = LocalColors.current
    val scope = rememberCoroutineScope()
    val now = rememberTickingNow()
    val name = model.stationName(offer.to)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        StateCardView(StateCard(StateCard.Tone.INFO, PlanText.NEXT_TRAIN_TITLE, PlanText.nextTrain(name, offer.departure, offer.platform)))
        model.matchMessage?.let { Text(it, fontSize = 13.sp, color = c.text) }
        BigButton(
            PlanText.BUTTON_TRACK_NEXT, { scope.launch { model.trackNextOffer() } },
            enabled = model.canTrackLeg(now), description = PlanText.a11yTrackNext(name)
        )
        BigButton(PlanText.BUTTON_DISMISS, { model.dismissOffer() }, style = ButtonStyle.GHOST, description = PlanText.A11Y_DISMISS_OFFER)
    }
}
