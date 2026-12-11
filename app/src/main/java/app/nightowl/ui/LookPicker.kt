package app.nightowl.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.nightowl.core.data.Prefs

/** Settings → Look: pick one of the app's styles, each shown as a small preview. */
@Composable
fun LookPicker() {
    val s by Prefs.settings.collectAsStateWithLifecycle()
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Styles.forEach { st -> LookCard(st.name, st.blurb, st.bg, st.card, st.text, st.dim, st.accent, st, s.appStyle == st.id) {
            Prefs.update { it.copy(appStyle = st.id) }
        } }
        LookCard("Classic", "Your phone's own colours (Material You)", Color(0xFF1C1B1F), Color(0xFF2B2930),
            Color(0xFFE6E1E5), Color(0xFFCAC4D0), NightIndigo, null, s.appStyle == "classic") {
            Prefs.update { it.copy(appStyle = "classic") }
        }
    }
}

@Composable
private fun LookCard(name: String, blurb: String, bg: Color, card: Color, text: Color, dim: Color, accent: Color,
                     st: AppStyle?, selected: Boolean, onPick: () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Row(
        Modifier.fillMaxWidth().clip(shape).background(bg)
            .border(if (selected) 2.dp else 1.dp, if (selected) accent else dim.copy(alpha = 0.3f), shape)
            .clickable(onClick = onPick).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // mini preview: a cover, a progress bar and a play button in the style's colours
        Box(Modifier.width(34.dp).height(48.dp).clip(RoundedCornerShape((st?.radius ?: 8.dp) / 3)).background(card))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(name, color = text, style = TextStyle(fontFamily = st?.display, fontWeight = st?.displayWeight, fontSize = 20.sp))
            Text(blurb, color = dim, style = TextStyle(fontFamily = st?.body, fontSize = 13.sp))
            Spacer(Modifier.height(8.dp))
            Box(Modifier.fillMaxWidth(0.7f).height(3.dp).clip(CircleShape).background(dim.copy(alpha = 0.3f))) {
                Box(Modifier.fillMaxWidth(0.45f).height(3.dp).background(accent))
            }
        }
        if (selected) Icon(Icons.Default.CheckCircle, "Selected", tint = accent, modifier = Modifier.size(26.dp))
        else Box(Modifier.size(26.dp).clip(CircleShape).background(accent.copy(alpha = 0.9f)))
    }
}
