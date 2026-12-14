package com.kevinpatrickfield.records

import com.thelightphone.sdk.EntryPoint
import com.thelightphone.sdk.LightEntryPoint
import com.thelightphone.sdk.shared.LightServerData
import com.thelightphone.toolmanager.ClientLeafNode
import com.thelightphone.toolmanager.ClientToolManifest
import com.thelightphone.toolmanager.FileBrowserSpec
import kotlinx.coroutines.flow.StateFlow

const val KEY_DIR = "key"

/**
 * Records has no server of its own. The Tool Manager gives it one folder, "Spotify key",
 * where the key file made by the laptop page is dropped.
 */
@EntryPoint
object ToolEntryPoint : LightEntryPoint {
    override suspend fun onToolCreate(serverData: StateFlow<LightServerData?>) {}

    override suspend fun onPushNotification(data: ByteArray) {}

    override fun getToolManagerManifest(): ClientToolManifest {
        return ClientToolManifest(
            title = "Vinyl",
            roots = listOf(
                ClientLeafNode(
                    FileBrowserSpec(
                        label = "Keys",
                        path = KEY_DIR,
                        headerText = "Upload records-key.txt from the Vinyl page, and a text file with your Claude API key (sk-ant-...).",
                    )
                )
            )
        )
    }
}
