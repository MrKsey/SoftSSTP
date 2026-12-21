package com.example.sstp_flutter

import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import kotlin.test.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/*
 * Unit test of the Kotlin portion of this plugin's implementation.
 *
 * SstpFlutterPlugin extends FlutterFragmentActivity, so the test runs under
 * Robolectric. Run it from the host app's Android project:
 * `./gradlew :sstp_flutter:testDebugUnitTest` in `SoftSSTP/android/`.
 */

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
internal class SstpFlutterPluginTest {
  @Test
  fun onMethodCall_getConnectionStartTime_returnsCurrentValue() {
    val plugin = SstpFlutterPlugin()

    val call = MethodCall("getConnectionStartTime", null)
    val mockResult: MethodChannel.Result = Mockito.mock(MethodChannel.Result::class.java)
    plugin.onMethodCall(call, mockResult)

    Mockito.verify(mockResult).success(connectionStartTime)
  }
}
