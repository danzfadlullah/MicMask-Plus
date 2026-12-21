package com.taocrypt.micmask

/**
 * round7 (item 5): which base files to pack when "also pack base models" is checked on voice export (pure logic, no tr() call, test VoiceExportBaseTest).
 * F0 algorithm RMVPE: HuBERT + RMVPE. FCPE: HuBERT + FCPE + RMVPE -- RMVPE is kept because the importer still requires RMVPE for its "base models still missing" check,
 * and the engine also falls back to RMVPE when FCPE is missing / fails to load; packing FCPE alone would make the other side show "base models still missing" after import. When this device has no FCPE file, pack only HuBERT + RMVPE as before ([Pick.fcpeMissing] = true, caller logs it).
 * File names are passed in by the caller (ModelStore.HUBERT / RMVPE / FCPE); base files missing on this device are not packed (same as before).
 */
object VoiceExportBase {
    data class Pick(val names: List<String>, val fcpeMissing: Boolean)

    fun pick(fcpe: Boolean, have: (String) -> Boolean, hubert: String, rmvpe: String, fcpeFile: String): Pick {
        val fcpeHave = fcpe && have(fcpeFile)
        val want = if (fcpeHave) listOf(hubert, fcpeFile, rmvpe) else listOf(hubert, rmvpe)
        return Pick(want.filter(have), fcpe && !fcpeHave)
    }
}
