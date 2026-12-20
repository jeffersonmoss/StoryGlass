package com.storyglass.narration.importer

/** Both preview builds import user-selected documents via the system picker. */
object BuildVariantImportCapabilities {
    const val enabled = true
    fun authorization(): ProductionImportAuthorization = SelectedDocument()
    private class SelectedDocument : ProductionImportAuthorization(GeneratedInstallFault.NONE)
}
