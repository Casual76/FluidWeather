package dev.pampa.fluidweather.wear

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.wear.compose.foundation.LocalReduceMotion
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import dev.antigravity.fluidengine.ui.fluid.FluidMotionPolicy
import dev.antigravity.fluidengine.ui.fluid.FluidMotionPolicyProvider
import dev.antigravity.fluidengine.ui.fluid.rememberFluidMotionPolicy
import dev.antigravity.fluidengine.ui.theme.AccentPreset
import dev.antigravity.fluidengine.wear.ambient.FluidAmbientState
import dev.antigravity.fluidengine.wear.ambient.LocalFluidWearAmbient
import dev.antigravity.fluidengine.wear.ambient.fluidBurnInShift
import dev.antigravity.fluidengine.wear.components.*
import dev.antigravity.fluidengine.wear.theme.FluidWearDimens as Size
import dev.antigravity.fluidengine.wear.theme.FluidWearTheme
import kotlinx.coroutines.delay

private val amethyst = AccentPreset("amethyst", "Ametista", Color(0xFF8C52D9), Color(0xFFB88CF2))

@Composable
internal fun WatchScreen(
  page: WeatherPage,
  ambient: FluidAmbientState,
  list: RefreshList = R38RefreshList,
  onRefresh: () -> Unit,
) {
  FluidWearTheme(brand = amethyst) {
    val motion = if (LocalReduceMotion.current || ambient.isAmbient) FluidMotionPolicy(0f) else rememberFluidMotionPolicy()
    FluidMotionPolicyProvider(motion) {
      CompositionLocalProvider(LocalFluidWearAmbient provides ambient) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
          if (ambient.isAmbient) {
            AmbientNow(page, ambient)
          } else {
            list.Content(page.refreshLabel, onRefresh) {
              if (page.rows.isEmpty()) {
                item {
                  Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Image(painterResource(R.drawable.weather_unknown_day), null, Modifier.size(Size.RowArtwork))
                    Heading(Modifier.fillMaxWidth(), stringResource(R.string.app_name))
                  }
                }
              }
              val status = if (page.rows.isEmpty()) page.status else FluidWearListStatus.Ready
              statusItems(status, page.rows, key = { it.key }) { line -> WeatherRow(line) }
            }
            var message by remember { mutableStateOf<String?>(null) }
            LaunchedEffect(page.feedback) {
              message = page.feedback
              delay(2500)
              message = null
            }
            FluidWearToast(message)
          }
        }
      }
    }
  }
}

@Composable
private fun Heading(modifier: Modifier, title: String) {
  Text(title, modifier.padding(top = Size.CapsulePaddingVertical),
    color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge,
    textAlign = TextAlign.Center)
}

@Composable
private fun WeatherRow(line: WeatherLine) {
  val type = MaterialTheme.typography
  val colors = MaterialTheme.colorScheme
  val modifier = Modifier.fillMaxWidth().padding(horizontal = Size.TransportGap).clearAndSetSemantics {
    contentDescription = line.speech
    if (line.style == LineStyle.Section) heading()
  }
  when (line.style) {
    LineStyle.Section -> Heading(modifier, line.text)
    LineStyle.Current -> Temperature(modifier, line)
    LineStyle.Forecast -> Forecast(modifier, line)
    LineStyle.Place -> Text(line.text, modifier, style = type.titleLarge, textAlign = TextAlign.Center)
    LineStyle.Notice -> Text(line.text, modifier, color = colors.primary,
      style = type.bodyMedium, textAlign = TextAlign.Center)
    LineStyle.Warning -> Text(line.text, modifier.padding(vertical = Size.RingInset), color = colors.error,
      style = if (line.key == "highlight") type.titleMedium else type.labelLarge, textAlign = TextAlign.Center)
    LineStyle.Body -> Text(line.text, modifier.padding(vertical = Size.RingInset), style = type.bodyMedium,
      textAlign = TextAlign.Start)
    LineStyle.Emphasis -> Text(line.text, modifier, style = type.titleMedium, textAlign = TextAlign.Center)
    LineStyle.Detail -> Text(line.text, modifier, color = colors.onSurfaceVariant, style = type.bodyMedium,
      textAlign = TextAlign.Center)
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
private fun Forecast(modifier: Modifier, line: WeatherLine) {
  val measure = rememberTextMeasurer()
  val type = MaterialTheme.typography
  val symbol = painterResource(requireNotNull(line.icon))
  BoxWithConstraints(modifier) {
    val room = (constraints.maxWidth - with(LocalDensity.current) {
      (Size.RowArtwork + Size.TimePillPaddingHorizontal).roundToPx()
    }).coerceAtLeast(1)
    val fits = measure.measure(line.text, type.titleMedium).size.width <= room &&
      measure.measure(line.detail.orEmpty(), type.bodySmall).size.width <= room
    if (fits) {
      FluidWearListRow(title = line.text, subtitle = line.detail, leading = {
        Image(symbol, null, Modifier.size(Size.IconLarge))
      })
    } else {
      Column(Modifier.fillMaxWidth().padding(vertical = Size.RingInset), horizontalAlignment = Alignment.CenterHorizontally) {
        Image(symbol, null, Modifier.size(Size.IconMedium))
        Text(line.text, style = type.titleMedium, textAlign = TextAlign.Center)
        Text(line.detail.orEmpty(), style = type.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
          textAlign = TextAlign.Center)
      }
    }
  }
}

@Composable
private fun AmbientNow(page: WeatherPage, ambient: FluidAmbientState) {
  val current = page.rows.firstOrNull { it.style == LineStyle.Current }
  val notice = (page.status as? FluidWearListStatus.Notice)?.text
  val place = page.rows.firstOrNull { it.style == LineStyle.Place }
  val time = page.rows.firstOrNull { it.key == "time" }
  val type = MaterialTheme.typography
  val measure = rememberTextMeasurer()
  BoxWithConstraints(Modifier.fillMaxSize().fluidBurnInShift(ambient), contentAlignment = Alignment.Center) {
    val width = (constraints.maxWidth * 0.72f).toInt()
    val secondary = notice ?: time?.text.orEmpty()
    val caption = type.bodySmall
    val title = type.numeralSmall
    val name = place?.takeIf { measure.measure(it.text, caption).size.width <= width }
    val showName = name != null && measure.measure(secondary, caption, constraints = Constraints(maxWidth = width)).size.height +
      measure.measure(current?.text.orEmpty(), title).size.height + measure.measure(name.text, caption).size.height <= width
    Column(Modifier.fillMaxWidth(0.72f), horizontalAlignment = Alignment.CenterHorizontally) {
      if (name != null && showName) Text(name.text, style = caption, color = Color.White, textAlign = TextAlign.Center)
      if (current != null) {
        Text(current.text, Modifier.clearAndSetSemantics { contentDescription = current.speech },
          style = if (measure.measure(current.text, title).size.width <= width) title else type.titleLarge,
          color = Color.White)
      }
      Text(secondary, style = caption, color = Color.White, textAlign = TextAlign.Center)
    }
  }
}
