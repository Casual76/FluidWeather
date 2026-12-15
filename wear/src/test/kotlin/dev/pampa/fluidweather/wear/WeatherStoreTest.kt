package dev.pampa.fluidweather.wear

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataItem
import com.google.android.gms.wearable.DataItemAsset
import com.google.android.gms.wearable.PutDataMapRequest
import dev.pampa.fluidweather.wear.contract.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WeatherStoreTest {
  private val context = ApplicationProvider.getApplicationContext<Context>()
  private val store = WeatherStore(context)

  @Test fun startupUsesTheWildcardNodeAndTheExactWeatherPath() {
    val uri = WeatherStore.readUri()
    assertEquals("wear", uri.scheme)
    assertEquals("*", uri.host)
    assertEquals(WatchProtocol.PATH, uri.path)
  }

  @Test fun changesPersistOutsideBackupAndDeleteEvenWithoutData() {
    store.receive(listOf(Event(item())))
    assertEquals(weather, store.weather.value)
    assertTrue(context.noBackupFilesDir.listFiles()!!.any { it.isFile })
    assertEquals(weather, WeatherStore(context).weather.value)
    store.receive(listOf(Event(item().setData(null), DataEvent.TYPE_DELETED)))
    assertNull(store.weather.value)
    assertNull(WeatherStore(context).weather.value)
  }

  @Test fun wrongPathMalformedDataFutureVersionAndOldEventsCannotReplaceLastGoodValue() {
    store.receive(listOf(Event(item())))
    store.receive(listOf(Event(item(path = WatchProtocol.PATH + "/other"), DataEvent.TYPE_DELETED),
      Event(item().setData(byteArrayOf(1, 2))), Event(item(payload = "{")), Event(item(payload = """{"version":2}""")),
      Event(item(weather.copy(generatedAtMillis = now - 1)))))
    assertEquals(weather, store.weather.value)
    assertEquals(weather, WeatherStore(context).weather.value)
  }

  @Test fun startupReadsExistingItemAndOnlyClearsAfterSuccessfulEmptyRead() {
    store.reconcile(store.beginRead(), listOf(item()))
    assertEquals(weather, store.weather.value)
    store.reconcile(store.beginRead(), null)
    store.reconcile(store.beginRead(), listOf(item(payload = "{}")))
    assertEquals(weather, store.weather.value)
    store.reconcile(store.beginRead(), emptyList())
    assertNull(store.weather.value)
    assertNull(WeatherStore(context).weather.value)
  }

  @Test fun slowReadCannotUndoALiveChangeOrResurrectDeletedData() {
    val first = store.beginRead()
    store.receive(listOf(Event(item())))
    store.reconcile(first, emptyList())
    assertEquals(weather, store.weather.value)
    val second = store.beginRead()
    store.receive(listOf(Event(item(), DataEvent.TYPE_DELETED)))
    store.reconcile(second, listOf(item()))
    assertNull(store.weather.value)
  }

  private fun item(value: WatchWeather = weather, path: String = WatchProtocol.PATH,
    payload: String = WatchWeatherCodec.encode(value).decodeToString()): DataItem {
    val request = PutDataMapRequest.create(path).apply {
      dataMap.putString(WatchProtocol.FIELD, payload)
    }.asPutDataRequest().setUrgent()
    return Item(request.uri, request.data)
  }

  private class Item(private val uri: Uri, private var bytes: ByteArray?) : DataItem {
    override fun getUri() = uri
    override fun getData() = bytes
    override fun getAssets(): Map<String, DataItemAsset> = emptyMap()
    override fun setData(data: ByteArray?): DataItem = apply { bytes = data }
    override fun freeze(): DataItem = this
    override fun isDataValid() = true
  }

  private class Event(private val item: DataItem, private val type: Int = DataEvent.TYPE_CHANGED) : DataEvent {
    override fun getType() = type
    override fun getDataItem() = item
    override fun freeze(): DataEvent = this
    override fun isDataValid() = true
  }
}
