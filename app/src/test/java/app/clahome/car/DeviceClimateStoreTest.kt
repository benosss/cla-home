package app.clahome.car

import android.content.Context
import app.clahome.core.Climate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** The saved climate lives in device-protected storage and survives a new store (a new process). */
@RunWith(RobolectricTestRunner::class)
class DeviceClimateStoreTest {

    @Test
    fun savesInDeviceProtectedStorageAndReadsItBackInANewProcess() {
        val context = RuntimeEnvironment.getApplication()
        assertNull(DeviceClimateStore(context).load())
        val saved = SavedClimate(Climate(19.5f, 20f, fan = 2, auto = false, ac = true, recirc = false, defrost = true, on = true), 1_795_200_000_000L)
        DeviceClimateStore(context).save(saved)
        assertEquals(saved, DeviceClimateStore(context).load())
        val raw = context.createDeviceProtectedStorageContext().getSharedPreferences("car_climate", Context.MODE_PRIVATE)
        assertEquals(ClimateCodec.encode(saved), raw.getString("last", null))
        // Unreadable data counts as never saved ("—"), never as a crash.
        raw.edit().putString("last", "garbage").commit()
        assertNull(DeviceClimateStore(context).load())
    }
}
