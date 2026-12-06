package com.fenix.apods.system

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.fenix.apods.engine.ApodsEngine
import com.fenix.apods.protocol.model.ListeningMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class NotificationActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val pendingResult = goAsync()
        val appContext = context.applicationContext
        val engine = ApodsEngine.getInstance(appContext)

        receiverScope.launch {
            try {
                runCatching {
                    when (action) {
                        ACTION_SET_LISTENING_MODE -> {
                            val wireByte = intent.getByteExtra(EXTRA_LISTENING_MODE_BYTE, 0)
                            val mode = ListeningMode.fromWireByte(wireByte)
                            if (mode != null) {
                                engine.setListeningMode(mode)
                            }
                        }

                        ACTION_CONNECT -> {
                            engine.connect()
                        }

                        ACTION_DISCONNECT -> {
                            engine.disconnect()
                        }
                    }
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        const val ACTION_SET_LISTENING_MODE = "com.fenix.apods.action.SET_LISTENING_MODE"
        const val ACTION_CONNECT = "com.fenix.apods.action.CONNECT"
        const val ACTION_DISCONNECT = "com.fenix.apods.action.DISCONNECT"
        const val EXTRA_LISTENING_MODE_BYTE = "extra_listening_mode_byte"

        private val receiverScope: CoroutineScope by lazy {
            CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        }
    }
}
