package app.clahome.car

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** The saved phone lives in device-protected storage, survives a new store (a new process) and clears for good. */
@RunWith(RobolectricTestRunner::class)
class DevicePhoneStoreTest {

    @Test
    fun savesReadsBackInANewProcessAndClears() {
        val context = RuntimeEnvironment.getApplication()
        assertNull(DevicePhoneStore(context).load())
        val saved = SavedPhone("Test Phone", "boot-1", 42_000L)
        DevicePhoneStore(context).save(saved)
        assertEquals(saved, DevicePhoneStore(context).load())
        DevicePhoneStore(context).clear()
        assertNull(DevicePhoneStore(context).load())
        val raw = context.createDeviceProtectedStorageContext().getSharedPreferences("car_phone", Context.MODE_PRIVATE)
        raw.edit().putString("last", "garbage").commit()
        assertNull(DevicePhoneStore(context).load())
    }
}
