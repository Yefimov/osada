package org.osada.model

/**
 * Equipment transports for tests. The Karma context serves no resources, so a real request there
 * is always a 404 -- which, before the loader learned to fail (antipattern review 2026-10-16,
 * finding 1), silently counted as an empty file. Tests that restore a save without caring about
 * equipment records install [installMissingFilesAsEmpty] to keep exactly that behaviour on purpose.
 */
internal object EquipmentTestTransport {
    const val EMPTY_FILE = """{"indexes":{},"units":{},"parsehints":[]}"""

    /** Every country file answers at once with an empty, valid body; the index answers "absent". */
    fun installMissingFilesAsEmpty() {
        Equipment.asyncLoad = false
        Equipment.transport =
            EquipmentFileTransport { path, settle ->
                if (path.endsWith("equipment-index.json")) {
                    settle(EquipmentFetch.Failed("not served in tests"))
                } else {
                    settle(EquipmentFetch.Loaded(EMPTY_FILE))
                }
                return@EquipmentFileTransport {}
            }
    }

    fun restoreDefault() {
        Equipment.transport = XhrEquipmentTransport
    }
}
