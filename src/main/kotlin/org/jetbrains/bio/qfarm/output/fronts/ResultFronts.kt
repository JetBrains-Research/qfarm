package org.jetbrains.bio.qfarm.output.fronts

import org.jetbrains.bio.qfarm.OUTPUT

/** final_rules_table.csv and final_rules_summary.txt from the rows of [buildExportRows]. */
fun exportAllRuleFormats(rows: List<ExportRuleRow>, verdicts: Map<Int, org.jetbrains.bio.qfarm.output.validate.Verdict>? = null) {
    writeCsv(rows, OUTPUT.rulesTreeCsv, verdicts)
    writeTxtLight(rows, OUTPUT.rulesTreeTxt)
}
