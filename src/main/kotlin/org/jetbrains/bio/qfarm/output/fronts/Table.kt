package org.jetbrains.bio.qfarm.output.fronts

import java.io.File

/** [verdicts] (validate only): status and dist columns per row id; null keeps the search header. */
fun writeCsv(rows: List<ExportRuleRow>, file: File, verdicts: Map<Int, org.jetbrains.bio.qfarm.output.validate.Verdict>? = null) {

    fun escapeCsv(value: String?): String {
        if (value.isNullOrEmpty()) return ""
        val escaped = value.replace("\"", "\"\"")
        return "\"$escaped\""
    }

    file.bufferedWriter().use { w ->

        // 🔹 New header (clean + ordered)
        w.appendLine(if (verdicts == null) "nID,pnID,rule,p_value,auc,plots" else "nID,pnID,rule,p_value,auc,status,dist,plots")

        for (r in rows) {

            val plots = flattenLabel(r.coloredLabel)

            w.appendLine(
                listOf(
                    r.id,
                    r.parentId ?: "",
                    escapeCsv(r.rule),
                    r.pValue ?: "",
                    r.auc ?: "",
                    *(if (verdicts == null) emptyArray() else arrayOf(verdicts[r.id]?.status ?: "", verdicts[r.id]?.distance ?: "")),
                    escapeCsv(plots)
                ).joinToString(",")
            )
        }
    }
}
