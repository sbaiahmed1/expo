package expo.modules.device

import android.content.ContentResolver
import android.provider.Settings
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

@RunWith(RobolectricTestRunner::class)
class DeviceNameTest {
  private val contentResolver = RuntimeEnvironment.getApplication().contentResolver

  @Test
  @Config(sdk = [31])
  fun usesTheBluetoothNameOnAndroid12() {
    Settings.Secure.putString(contentResolver, "bluetooth_name", "Bluetooth name")
    Settings.Global.putString(contentResolver, Settings.Global.DEVICE_NAME, "Device name")

    assertEquals("Bluetooth name", DeviceModule.getDeviceName(contentResolver))
  }

  @Test
  @Config(sdk = [31], shadows = [RestrictedSecureSettings::class])
  fun usesTheDeviceNameWhenTheBluetoothNameIsNotReadable() {
    Settings.Global.putString(contentResolver, Settings.Global.DEVICE_NAME, "Device name")

    assertEquals("Device name", DeviceModule.getDeviceName(contentResolver))
  }

  @Implements(Settings.Secure::class)
  class RestrictedSecureSettings {
    companion object {
      @JvmStatic
      @Implementation
      fun getString(contentResolver: ContentResolver, name: String): String? {
        throw SecurityException("Settings key: <$name> is only readable to apps with targetSdkVersion lower than or equal to: 31")
      }
    }
  }
}
