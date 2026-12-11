package com.kaivoflow.core.rpa.catalog.guides

import com.kaivoflow.core.rpa.catalog.ActionGuide

/** (i) help for the Compression actions. */
internal object CompressionGuides : GuideBook() {
    override val all: Map<String, ActionGuide> = mapOf(
    "Compression.Zip" to g(
        "Pick or type the ZIP file to make, like Download/photos.zip.",
        "Pick the files or folders to pack.",
        "Type a password if you want it locked.",
        example = "Zip %Files% (today's photos) into Download/today.zip, then share one ZIP instead of 30 photos.",
    ),
    "Compression.Unzip" to g(
        "Pick the ZIP file.",
        "Pick the folder to unpack into.",
        "Type the password if the ZIP is locked.",
        example = "Unzip Download/report.zip into Documents/Report → Read from CSV file Documents/Report/data.csv.",
    ),
    )
}
