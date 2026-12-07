package dev.pampa.fluidweather.feature.assistant

import dev.antigravity.fluidengine.aiui.strings.FluidAiSettingsStrings
import dev.antigravity.fluidengine.aiui.strings.FluidAssistantStrings
import dev.antigravity.fluidengine.foundation.FluidLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * L'app e' bilingue: in 4.0 `FluidAssistantStrings.of(language)` e `FluidAiSettingsStrings.of(language)`
 * portano la base completa IT/EN dell'engine, su cui `AiUiStrings` applica le parole di FluidWeather.
 * Il test controlla che in inglese nessun campo resti bloccato sull'italiano di serie (salvo le parole
 * identiche fra le due lingue nel catalogo inglese dell'engine).
 */
class AiUiStringsTest {

  private fun stringFields(type: Class<*>) =
    type.declaredMethods.filter { it.name.startsWith("get") && it.parameterCount == 0 && it.returnType == String::class.java }

  @Test
  fun `ogni parola dell'assistente in inglese proviene dalle risorse o dal catalogo inglese 4_0`() {
    val built = assistantStrings(FluidLanguage.English) { "risorsa-$it" }
    val italian = FluidAssistantStrings()
    val english = FluidAssistantStrings.of(FluidLanguage.English)
    val fields = stringFields(FluidAssistantStrings::class.java)
    assertTrue("nessun campo letto per riflessione", fields.size > 80)
    fields.forEach { getter ->
      val value = getter.invoke(built) as String
      val itDefault = getter.invoke(italian) as String
      val enDefault = getter.invoke(english) as String
      if (enDefault != itDefault) {
        assertNotEquals("${getter.name} e' rimasto al default italiano", itDefault, value)
      }
      assertTrue(
        "${getter.name} non proviene ne' dalle risorse ne' dal catalogo inglese: '$value'",
        value.startsWith("risorsa-") || value == enDefault,
      )
    }
  }

  @Test
  fun `ogni parola delle impostazioni in inglese proviene dalle risorse o dal catalogo inglese 4_0`() {
    val built = aiSettingsStrings(FluidLanguage.English) { "risorsa-$it" }
    val italian = FluidAiSettingsStrings()
    val english = FluidAiSettingsStrings.of(FluidLanguage.English)
    val fields = stringFields(FluidAiSettingsStrings::class.java)
    assertTrue("nessun campo letto per riflessione", fields.size > 100)
    fields.forEach { getter ->
      val value = getter.invoke(built) as String
      val itDefault = getter.invoke(italian) as String
      val enDefault = getter.invoke(english) as String
      if (enDefault != itDefault) {
        assertNotEquals("${getter.name} e' rimasto al default italiano", itDefault, value)
      }
      assertTrue(
        "${getter.name} non proviene ne' dalle risorse ne' dal catalogo inglese: '$value'",
        value.startsWith("risorsa-") || value == enDefault,
      )
    }
  }

  @Test
  fun `le tre guide hanno quattro passi e i loro indirizzi`() {
    val strings = aiSettingsStrings(FluidLanguage.English) { "risorsa-$it" }
    dev.antigravity.fluidengine.ai.provider.ProviderId.entries.forEach { provider ->
      val guide = strings.guide(provider)
      assertEquals(4, guide.steps.size)
      assertTrue(guide.consoleUrl.startsWith("https://${guide.consoleHost}"))
    }
  }

  @Test
  fun `la frase di un gruppo di strumenti c'e' solo per i gruppi dell'app`() {
    val strings = assistantStrings(FluidLanguage.English) { "risorsa-$it" }
    val tier = dev.antigravity.fluidengine.ai.provider.ModelTier.CHAT
    dev.pampa.fluidweather.core.ai.tools.ToolGroup.entries.forEach { group ->
      assertTrue("senza frase: ${group.id}", strings.statusFor(group.statusKey, tier) != null)
    }
    assertEquals(null, strings.statusFor("chiave-ignota", tier))
  }
}
