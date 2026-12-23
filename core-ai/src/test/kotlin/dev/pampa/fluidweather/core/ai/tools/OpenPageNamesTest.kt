package dev.pampa.fluidweather.core.ai.tools

import android.content.res.Configuration
import java.time.ZoneOffset
import java.util.Locale
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Aria apre le pagine coi nomi che si leggono nell'app: «nowcast» e «benchmark» sono nomi nostri. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OpenPageNamesTest {
  @Test fun `apri risponde col titolo della pagina, e la descrizione lo insegna`() = runBlocking {
    for (locale in listOf(Locale.ITALIAN, Locale.ENGLISH)) {
      val app = RuntimeEnvironment.getApplication()
      val resources = app.createConfigurationContext(Configuration(app.resources.configuration).apply { setLocale(locale) }).resources
      val sink = object : ActionSink { override suspend fun perform(action: AssistantAction) = ActionOutcome.DONE }
      val context = ToolContext({ error("niente fonti") }, { error("niente unita'") }, { resources }, locale, ZoneOffset.UTC, 0L, null, true, sink)
      for (target in OpenTarget.entries) {
        val title = resources.getString(target.titleRes())
        assertEquals("fatto: aperto \"$title\"", OpenPageTool().run(buildJsonObject { put("pagina", target.id) }, context).text)
        if (target == OpenTarget.NOWCAST || target == OpenTarget.BENCHMARK) assertTrue(title, "«$title»" in OpenPageTool().description)
      }
    }
  }
}
