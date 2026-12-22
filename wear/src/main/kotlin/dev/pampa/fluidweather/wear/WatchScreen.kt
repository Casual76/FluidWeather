package dev.pampa.fluidweather.wear

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.wear.compose.foundation.LocalReduceMotion
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.TimeText
import androidx.wear.compose.material3.TimeTextDefaults
import androidx.wear.compose.material3.Text
import dev.antigravity.fluidengine.ui.fluid.FluidMotionPolicy
import dev.antigravity.fluidengine.ui.fluid.FluidMotionPolicyProvider
import dev.antigravity.fluidengine.ui.fluid.rememberFluidMotionPolicy
import dev.antigravity.fluidengine.wear.ambient.FluidAmbientState
import dev.antigravity.fluidengine.wear.ambient.LocalFluidWearAmbient
import dev.antigravity.fluidengine.wear.ambient.fluidBurnInShift
import dev.antigravity.fluidengine.wear.components.*
import dev.antigravity.fluidengine.wear.theme.FluidWearDimens as Size
import dev.antigravity.fluidengine.wear.theme.FluidWearTheme
import kotlinx.coroutines.delay

@Composable
internal fun WatchScreen(
  page: WeatherPage,
  ambient: FluidAmbientState,
  content: @Composable () -> Unit,
) {
  FluidWearTheme {
    val motion = if (LocalReduceMotion.current || ambient.isAmbient) FluidMotionPolicy(0f) else rememberFluidMotionPolicy()
    FluidMotionPolicyProvider(motion) {
      CompositionLocalProvider(LocalFluidWearAmbient provides ambient) {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
          if (ambient.isAmbient) {
            AmbientNow(page, ambient)
          } else {
            page.sky?.let { WatchSkyScene(it) }
            val colors = MaterialTheme.colorScheme
            val scheme = remember(colors, page.sky != null) {
              if (page.sky == null) colors else watchSkyColors(colors)
            }
            val type = MaterialTheme.typography
            val density = LocalDensity.current.density
            val typography = remember(type, density, page.sky != null) {
              if (page.sky == null) type else type.overSky(density)
            }
            MaterialTheme(colorScheme = scheme, typography = typography, content = content)
          }
        }
      }
    }
  }
}

@Composable
internal fun InteractivePage(page: WeatherPage, onRefresh: () -> Unit) {
  val refreshing = page.alreadyQueued != null
  var attempts by remember(page.feedback) { mutableIntStateOf(0) }
  val action = CustomAccessibilityAction(page.refreshLabel) {
    if (refreshing) attempts++ else onRefresh()
    true
  }
  val strings = FluidWearRefreshStrings(page.refreshLabel, page.feedback.orEmpty())
  CompositionLocalProvider(LocalFluidWearRefreshStrings provides strings) {
    key(LocalDensity.current.fontScale, page.rows.isEmpty()) {
      val state = rememberFluidWearListState()
      val extra = Size.TransportGap * (LocalDensity.current.fontScale - 1f).coerceAtLeast(0f)
      AppScaffold(timeText = {
        if (!state.canScrollBackward) key(page.timePattern) {
          // L’arco dell’attesa passa sopra le cifre.
          TimeText(modifier = if (refreshing) Modifier.offset(y = Size.RingInset) else Modifier,
            timeSource = TimeTextDefaults.rememberTimeSource(page.timePattern))
        }
      }) {
        FluidWearList(title = null, state = state, onRefresh = onRefresh, refreshing = refreshing,
          refreshFromBezel = false) {
          item { Spacer(Modifier.fillMaxWidth().height(Size.RingInset + extra)) }
          val notice = page.status as? FluidWearListStatus.Notice
          if (page.rows.isEmpty() && notice != null) {
            item {
              Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Image(painterResource(R.drawable.weather_unknown_day), null, Modifier.size(Size.RowArtwork))
                Heading(Modifier.fillMaxWidth(), stringResource(R.string.app_name))
              }
            }
            // noticeItem non espone il Modifier necessario per l'azione TalkBack.
            item {
              Text(notice.text, Modifier.fillMaxWidth().padding(Size.TransportGap).clearAndSetSemantics {
                contentDescription = notice.text
                customActions = listOf(action)
              }, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
                textAlign = TextAlign.Center)
            }
          } else {
            items(page.rows, key = { it.key }) { line -> WeatherRow(line, action, onSky = page.sky != null) }
          }
        }
      }
    }
  }

  var message by remember { mutableStateOf<String?>(null) }
  LaunchedEffect(page.feedback, attempts) {
    message = if (attempts == 0) page.feedback else page.alreadyQueued
    if (message != null) {
      delay(2500)
      message = null
    }
  }
  FluidWearToast(message)
}

@Composable
private fun Heading(modifier: Modifier, title: String) {
  Text(title, modifier.padding(top = Size.CapsulePaddingVertical),
    color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge,
    textAlign = TextAlign.Center)
}

@Composable
private fun WeatherRow(line: WeatherLine, action: CustomAccessibilityAction, onSky: Boolean) {
  val type = MaterialTheme.typography
  val colors = MaterialTheme.colorScheme
  val modifier = Modifier.fillMaxWidth().padding(horizontal = Size.TransportGap).clearAndSetSemantics {
    contentDescription = line.speech
    if (line.style == LineStyle.Section) heading()
    if (line.key == "now") customActions = listOf(action)
  }
  when (line.style) {
    LineStyle.Section -> Heading(modifier, line.text)
    LineStyle.Current -> Temperature(modifier, line)
    LineStyle.Forecast -> Forecast(modifier, line, onSky)
    LineStyle.Place -> WholeWords(line.text, modifier, type.titleLarge)
    LineStyle.Notice -> WholeWords(line.text, modifier, type.bodyMedium, colors.primary)
    // Sul cielo il solo colore del testo non basta a distinguere un'allerta dalle altre righe.
    LineStyle.Warning -> WholeWords(line.text, modifier.padding(vertical = Size.RingInset)
      .background(severityColor(line.severity), MaterialTheme.shapes.large)
      .padding(Size.TransportGap, Size.CapsulePaddingVertical),
      (if (line.key == "highlight") type.titleMedium else type.labelLarge).copy(shadow = null), Color.Black)
    LineStyle.Body -> WholeWords(line.text, modifier.padding(vertical = Size.RingInset), type.bodyMedium, textAlign = TextAlign.Start)
    LineStyle.Emphasis -> WholeWords(line.text, modifier, type.titleMedium)
    LineStyle.Detail -> WholeWords(line.text, modifier, type.bodyMedium, colors.onSurfaceVariant)
  }
}

/** A capo solo fra una parola e l'altra: se col testo grande una parola e' piu' larga del quadrante, il testo si rimpicciolisce di quel che basta. */
@Composable
private fun WholeWords(text: String, modifier: Modifier, style: TextStyle, color: Color = Color.Unspecified, textAlign: TextAlign = TextAlign.Center) {
  val measure = rememberTextMeasurer()
  // «km/h» non va a capo dopo la barra.
  val shown = text.replace("/", "/\u2060")
  BoxWithConstraints(modifier) {
    val room = constraints.maxWidth
    val fitting = remember(shown, style, room, LocalDensity.current) {
      generateSequence(1f) { (it - 0.05f).takeIf { next -> next >= 0.5f } }
        .map { style.copy(fontSize = style.fontSize * it, lineHeight = style.lineHeight * it) }
        .let { sizes -> sizes.firstOrNull { size -> shown.split(' ').all { measure.measure(it, size).size.width <= room } } ?: sizes.last() }
    }
    Text(shown, Modifier.fillMaxWidth(), color = color, style = fitting, textAlign = textAlign)
  }
}

@Composable
private fun Temperature(modifier: Modifier, line: WeatherLine) {
  val measure = rememberTextMeasurer()
  val type = MaterialTheme.typography
  BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
    val size = if (LocalDensity.current.fontScale > 1.3f) Size.RowArtwork else Size.DiscMedium
    val space = constraints.maxWidth - with(LocalDensity.current) { (size + Size.RingInset).roundToPx() }
    val style = listOf(type.numeralMedium, type.numeralSmall, type.numeralExtraSmall, type.titleLarge)
      .firstOrNull { measure.measure(line.text, it).size.width <= space } ?: type.titleMedium
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Size.RingInset)) {
      Image(painterResource(requireNotNull(line.icon)), null, Modifier.size(size))
      Text(line.text, style = style)
    }
  }
}

@Composable
private fun Forecast(modifier: Modifier, line: WeatherLine, onSky: Boolean) {
  val measure = rememberTextMeasurer()
  val type = MaterialTheme.typography
  val symbol = painterResource(requireNotNull(line.icon))
  BoxWithConstraints(modifier) {
    val room = (constraints.maxWidth - with(LocalDensity.current) {
      (Size.RowArtwork + Size.TimePillPaddingHorizontal).roundToPx()
    }).coerceAtLeast(1)
    val fits = measure.measure(line.text, type.titleMedium).size.width <= room &&
      measure.measure(line.detail.orEmpty(), type.bodySmall).size.width <= room
    // Dal 150% la riga dell'engine toglie l'icona, che qui è l'unica a dire se c'è il sole o la neve.
    if (fits && LocalDensity.current.fontScale < 1.5f) {
      FluidWearListRow(title = line.text, subtitle = line.detail, leading = {
        Symbol(symbol, Size.IconLarge, onSky)
      })
    } else {
      Column(Modifier.fillMaxWidth().padding(vertical = Size.RingInset), horizontalAlignment = Alignment.CenterHorizontally) {
        Symbol(symbol, Size.IconMedium, onSky)
        Text(line.text, style = type.titleMedium, textAlign = TextAlign.Center)
        Text(line.detail.orEmpty(), style = type.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
          textAlign = TextAlign.Center)
      }
    }
  }
}

/** Sul cielo chiaro il grigio della nebbia e l'azzurro delle gocce si perdono: un tondo scuro li stacca di almeno 3:1. */
@Composable
private fun Symbol(symbol: Painter, size: Dp, onSky: Boolean) {
  Box(Modifier.size(size + Size.TimePillPaddingHorizontal)
    .background(if (onSky) Color.Black.copy(alpha = 0.4f) else Color.Transparent, CircleShape),
    contentAlignment = Alignment.Center) {
    Image(symbol, null, Modifier.size(size))
  }
}

@Composable
private fun AmbientNow(page: WeatherPage, ambient: FluidAmbientState) {
  val current = page.rows.firstOrNull { it.style == LineStyle.Current }
  val notice = (page.status as? FluidWearListStatus.Notice)?.text
  val place = page.rows.firstOrNull { it.style == LineStyle.Place }
  val time = page.rows.firstOrNull { it.key == "time" }
  val alert = page.rows.firstOrNull { it.key == "highlight" }
  val ink = MaterialTheme.colorScheme.onSurface
  val type = MaterialTheme.typography
  val measure = rememberTextMeasurer()
  BoxWithConstraints(Modifier.fillMaxSize().fluidBurnInShift(ambient), contentAlignment = Alignment.Center) {
    val width = (constraints.maxWidth * 0.72f).toInt()
    val secondary = notice ?: time?.text.orEmpty()
    val caption = type.bodySmall
    val alertText = alert?.let {
      if (measure.measure(it.text, caption).size.width <= width) it.text else it.detail
    }
    val lines = Constraints(maxWidth = width)
    val clockStyle = type.labelMedium
    val detailsHeight = measure.measure(page.watchTime, clockStyle).size.height +
      measure.measure(secondary, caption, constraints = lines).size.height +
      (alertText?.let { measure.measure(it, caption).size.height } ?: 0)
    val title = listOf(type.numeralSmall, type.numeralExtraSmall, type.titleLarge).firstOrNull {
      val size = measure.measure(current?.text.orEmpty(), it).size
      size.width <= width && size.height + detailsHeight <= width
    } ?: type.titleMedium
    val name = place?.takeIf {
      val measured = measure.measure(it.text, caption).size
      val tempHeight = current?.let { row -> measure.measure(row.text, title).size.height } ?: 0
      measured.width <= width && measured.height + tempHeight + detailsHeight <= width
    }
    Column(Modifier.fillMaxWidth(0.72f), horizontalAlignment = Alignment.CenterHorizontally) {
      Text(page.watchTime, style = clockStyle, color = ink)
      if (name != null) Text(name.text, style = caption, color = ink, textAlign = TextAlign.Center)
      if (current != null) {
        Text(current.text, Modifier.clearAndSetSemantics { contentDescription = current.speech },
          style = title, color = ink)
      }
      if (alert != null && alertText != null) {
        Text(alertText, Modifier.clearAndSetSemantics { contentDescription = alert.speech },
          style = caption, color = ink, textAlign = TextAlign.Center)
      }
      Text(secondary, style = caption, color = ink, textAlign = TextAlign.Center)
    }
  }
}
