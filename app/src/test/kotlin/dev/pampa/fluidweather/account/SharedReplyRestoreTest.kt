package dev.pampa.fluidweather.account

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.account.AccountState
import dev.antigravity.fluidengine.account.PampaAccount
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalHost
import dev.antigravity.fluidengine.ui.fluid.LocalFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.core.data.DataWipeGuard
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Una rotazione, o il tema che cambia, a risposta scritta a meta': il foglio torna com'era. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "it-rIT-w360dp-h1200dp-hdpi")
class SharedReplyRestoreTest {
  @get:Rule val compose = createComposeRule()

  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val language = Locale.getDefault()

  @Before fun start() {
    Locale.setDefault(Locale.ITALY)
    val now = System.currentTimeMillis()
    val payload = """{\"v\":1,\"type\":\"forecast\",\"place\":\"Borgo Prova\",\"at\":$now,\"tempC\":12.0}"""
    FakePampaStore.received =
      """{"id":"i1","from":{"id":"marta","kind":"person","name":"${FakePampaStore.PERSON}"},"kind":"copy","title":"Borgo Prova","payload":"$payload","at":$now}"""
    FakePampaStore.install(signedIn = true)
  }

  @After fun stop() {
    FakePampaStore.received = null
    FakePampaStore.remove()
    Locale.setDefault(language)
  }

  @Test fun laRispostaScrittaAMetaTornaDopoUnaRotazione() {
    val guard = DataWipeGuard()
    val store = PampaSharedForecastsStore(guard)
    runBlocking { store.refresh(app, (PampaAccount.state(app).value as AccountState.SignedIn).profile.id) }
    val wipes = MutableStateFlow(0L)
    val restoration = StateRestorationTester(compose)
    restoration.setContent {
      FluidTheme(settings = EngineSettings(reducedMotion = true), systemBars = false) {
        val host = rememberFluidGlassModalHostState()
        CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
          Box(Modifier.fillMaxSize()) {
            val ui = rememberHomeSharedForecastsUi(store, guard, wipes, onSavePlace = { SaveSharedPlaceOutcome.SAVED })
            Column { ui.gridSection() }
            ui.overlaySheets()
            FluidGlassModalHost(state = host, backdrop = null)
          }
        }
      }
    }
    compose.onNode(hasText("Borgo Prova") and hasClickAction()).performClick()
    compose.onNodeWithContentDescription("Da ${FakePampaStore.PERSON}").performClick()
    compose.onNode(hasText("Rispondi") and hasClickAction()).performClick()
    compose.onNode(hasSetTextAction()).performTextReplacement("Porto io l'ombrello")

    restoration.emulateSavedInstanceStateRestore()

    compose.onNode(hasSetTextAction()).assertTextContains("Porto io l'ombrello")
  }
}
