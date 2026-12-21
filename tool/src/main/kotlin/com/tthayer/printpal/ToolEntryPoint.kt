package com.tthayer.printpal

import com.thelightphone.sdk.EntryPoint
import com.thelightphone.sdk.LightEntryPoint
import com.thelightphone.toolmanager.ClientLeafNode
import com.thelightphone.toolmanager.ClientToolManifest
import com.thelightphone.toolmanager.FileBrowserSpec

@EntryPoint
object ToolEntryPoint : LightEntryPoint {

    // Saved PDFs land in files/shared/exports, which LightOS exposes through
    // the Tool Manager so they can be downloaded and printed from a computer.
    // Not backed up: exports contain copies of the user's own photos/notes.
    override fun getToolManagerManifest(): ClientToolManifest = ClientToolManifest(
        title = "PrintPal",
        roots = listOf(
            ClientLeafNode(
                FileBrowserSpec(label = "Printed PDFs", path = "exports"),
                canBeBackedUp = false,
            ),
        ),
    )
}
