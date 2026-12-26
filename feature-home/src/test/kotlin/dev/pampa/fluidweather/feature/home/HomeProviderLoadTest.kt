package dev.pampa.fluidweather.feature.home

import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.weather.EmptyRoundException
import dev.pampa.fluidweather.core.weather.FetchFailureKind
import dev.pampa.fluidweather.core.weather.ProviderFetchSummary
import dev.pampa.fluidweather.core.weather.failureTextOf
import dev.pampa.fluidweather.strings.R
import java.net.UnknownHostException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class HomeProviderLoadTest {
  @Test fun ilGiroVuotoDistingueLaReteDaiServizi() {
    val waiting = HomeUiState()
    val network = ProviderFetchSummary("a", 0, failureTextOf(UnknownHostException()))
    val service = ProviderFetchSummary("b", 0, "HTTP 503")
    fun message(vararg errors: ProviderFetchSummary) =
      waiting.finishLoad(EmptyRoundException(errors.toList()), online = true).providerMessageRes

    assertEquals(R.string.common_waiting_providers, waiting.providerMessageRes)
    assertEquals(R.string.radar_trouble_network, waiting.finishLoad(null, online = false).providerMessageRes)
    assertEquals(R.string.radar_trouble_network, message(network))
    assertEquals(R.string.common_providers_unavailable, message(network, service))
    assertEquals(R.string.common_providers_unavailable, message())
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  @Test fun alRitornoDellaReteUnSoloTentativoSeLaHomeRestaVuota() = runTest {
    val online = MutableSharedFlow<Boolean>()
    val home = MutableStateFlow(HomeUiState(loading = false))
    var attempts = 0
    val job = backgroundScope.launch { retryHomeOnReconnect(online, home) { attempts++ } }
    runCurrent()
    suspend fun network(up: Boolean) {
      online.emit(up)
      runCurrent()
    }
    network(true)
    assertEquals(0, attempts)
    network(false)
    network(true)
    network(true)
    assertEquals(1, attempts)

    home.value = HomeUiState()
    network(false)
    network(true)
    assertEquals(1, attempts)
    home.value = home.value.finishLoad(null, online = true)
    runCurrent()
    assertEquals(2, attempts)

    fun hourAt(millis: Long) = HomeUiState(loading = false, fusedHours = listOf(FusedHour(millis, emptyMap(), null)))
    home.value = hourAt(System.currentTimeMillis())
    network(false)
    network(true)
    assertEquals(2, attempts)
    // Solo ore gia' passate: la pagina e' vuota lo stesso.
    home.value = hourAt(0L)
    assertEquals(FetchFailureKind.NETWORK, home.value.finishLoad(null, online = false).providerFailure)
    network(false)
    network(true)
    assertEquals(3, attempts)
    job.cancel()
  }
}
