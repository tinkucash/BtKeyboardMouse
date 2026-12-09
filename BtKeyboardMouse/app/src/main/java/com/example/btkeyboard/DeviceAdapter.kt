package com.example.btkeyboard

import android.annotation.SuppressLint
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothProfile
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton

@SuppressLint("NotifyDataSetChanged")
class DeviceAdapter(
    private val stateOf: (BluetoothDevice) -> Int,
    private val onClick: (BluetoothDevice) -> Unit
) : RecyclerView.Adapter<DeviceAdapter.VH>() {

    private var items: List<BluetoothDevice> = emptyList()

    fun submit(list: List<BluetoothDevice>) {
        items = list
        notifyDataSetChanged()
    }

    fun refreshStates() = notifyDataSetChanged()

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val name: TextView = v.findViewById(R.id.deviceName)
        val info: TextView = v.findViewById(R.id.deviceInfo)
        val button: MaterialButton = v.findViewById(R.id.btnConnect)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_device, parent, false))

    override fun getItemCount() = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val d = items[position]
        holder.name.text = d.displayName()
        val isPc = d.bluetoothClass?.majorDeviceClass == BluetoothClass.Device.Major.COMPUTER
        holder.info.text = d.address + if (isPc) "  •  Computer" else ""

        when (stateOf(d)) {
            BluetoothProfile.STATE_CONNECTED -> {
                holder.button.text = "Disconnect"
                holder.button.isEnabled = true
            }
            BluetoothProfile.STATE_CONNECTING -> {
                holder.button.text = "Cancel"
                holder.button.isEnabled = true
            }
            BluetoothProfile.STATE_DISCONNECTING -> {
                holder.button.text = "..."
                holder.button.isEnabled = false
            }
            else -> {
                holder.button.text = "Connect"
                holder.button.isEnabled = true
            }
        }
        holder.button.setOnClickListener { onClick(d) }
    }
}
