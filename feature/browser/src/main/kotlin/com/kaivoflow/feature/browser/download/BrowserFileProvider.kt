package com.kaivoflow.feature.browser.download

import androidx.core.content.FileProvider

/** Own subclass so it never clashes with another FileProvider declared by the app. */
class BrowserFileProvider : FileProvider()

