package dev.pampa.fluidweather.core.ui

import androidx.compose.runtime.compositionLocalOf

/**
 * Se l'app puo' parlare di Account Pampa: sincronizzazione, copie sull'account, persone e luoghi condivisi. Lo fornisce
 * `FluidWeatherNavHost` da `AppGraph.pampaAccountOpen`; di serie e' vero, come per chi e' gia' dentro. Si legge al livello
 * della schermata e si passa giu' come valore: un foglio puo' essere composto altrove, dove questo non arriva.
 */
val LocalPampaAccountOpen = compositionLocalOf { true }
