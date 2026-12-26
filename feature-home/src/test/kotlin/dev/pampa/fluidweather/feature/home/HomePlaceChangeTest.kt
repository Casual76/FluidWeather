package dev.pampa.fluidweather.feature.home

import dev.pampa.fluidweather.core.data.SelectedPlaceStore
import dev.pampa.fluidweather.core.model.Place
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class HomePlaceChangeTest {
  @Test fun seLArchivioNonScriveAvvisaETieneIlPostoScelto() = runTest {
    val selection = SelectedPlaceStore().apply { select(7L) }
    var warnings = 0
    for (target in listOf(9L, Place.GPS_ID)) {
      changeSavedPlace({ throw IOException() }, { warnings++ }) { selection.select(target) }
      assertEquals(7L, selection.current())
    }
    assertEquals(2, warnings)
    changeSavedPlace({ false }, { warnings++ }) { selection.select(9L) }
    assertEquals(3, warnings)
    assertEquals(7L, selection.current())
    changeSavedPlace({ true }, { fail() }) { selection.select(9L) }
    assertEquals(9L, selection.current())
  }

  @Test fun unaCancellazioneNonDiventaUnAvviso() = runTest {
    try {
      changeSavedPlace({ throw CancellationException() }, { fail() }) { fail() }
      fail()
    } catch (_: CancellationException) { }
  }
}
