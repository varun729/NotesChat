package dev.noteschat

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.InputDevice

/** What differs between phones. */
object Phone {
    /** Xiaomi, Redmi and Poco phones all give this name. They close apps in the background unless the user allows them to stay. */
    val isXiaomi get() = Build.MANUFACTURER.equals("Xiaomi", ignoreCase = true)

    /** Whether the phone comes with an S Pen. Then only the pen draws, so that a resting hand does no harm. */
    fun hasPen(context: Context): Boolean = context.packageManager.hasSystemFeature("com.sec.feature.spen_usp") ||
        // Other brands often call the screen itself a pen device.
        Build.MANUFACTURER.equals("samsung", ignoreCase = true) && InputDevice.getDeviceIds().any { InputDevice.getDevice(it)?.supportsSource(InputDevice.SOURCE_STYLUS) == true }

    /** The page of this app in the phone's settings. */
    fun settings(context: Context) = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
}
