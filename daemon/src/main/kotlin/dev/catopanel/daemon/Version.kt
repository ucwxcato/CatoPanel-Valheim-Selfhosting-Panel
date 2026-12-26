package dev.catopanel.daemon

/** Set in the root build file. "dev" when it does not run from a built package. */
val VERSION: String = PanelConfig::class.java.`package`?.implementationVersion ?: "dev"
