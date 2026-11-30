package dev.animetts.tts

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.PowerManager
import org.json.JSONObject

/** Whole-device readings. Android can omit each property independently. */
internal data class DeviceReading(
    val capacityPercent: Int?, val chargeMicroAh: Int?, val energyNanoWh: Long?,
    val currentMicroA: Int?, val plugged: Int?, val batteryTempC: Double?, val thermalStatus: Int?
) {
    fun json() = JSONObject().apply {
        put("capacityPercent", capacityPercent ?: JSONObject.NULL)
        put("chargeMicroAh", chargeMicroAh ?: JSONObject.NULL)
        put("energyNanoWh", energyNanoWh ?: JSONObject.NULL)
        put("currentMicroA", currentMicroA ?: JSONObject.NULL)
        put("plugged", plugged ?: JSONObject.NULL)
        put("batteryTempC", batteryTempC ?: JSONObject.NULL)
        put("thermalStatus", thermalStatus ?: JSONObject.NULL)
    }

    companion object {
        fun sample(context: Context): DeviceReading {
            val bm = context.getSystemService(BatteryManager::class.java)
            val event = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            fun prop(id: Int) = bm?.getIntProperty(id)?.takeUnless { it == Int.MIN_VALUE }
            fun extra(key: String) = event?.takeIf { it.hasExtra(key) }?.getIntExtra(key, 0)
            return DeviceReading(
                prop(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 },
                prop(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)?.takeIf { it >= 0 },
                bm?.getLongProperty(BatteryManager.BATTERY_PROPERTY_ENERGY_COUNTER)?.takeIf { it >= 0 },
                prop(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW), extra(BatteryManager.EXTRA_PLUGGED),
                extra(BatteryManager.EXTRA_TEMPERATURE)?.div(10.0),
                context.getSystemService(PowerManager::class.java)?.currentThermalStatus
            )
        }
    }
}
