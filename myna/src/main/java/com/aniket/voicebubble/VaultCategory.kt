// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

/**
 * The Vault's fixed categories (one per document; no folders, no tags) and the guess from a file name, which the user
 * confirms on Save. Pure (VaultCategoryTest).
 */
enum class VaultCategory(val code: String, val title: String) {
    IDS("ids", "IDs"), EDUCATION("edu", "Education"), MONEY("money", "Money"), HEALTH("health", "Health"),
    VEHICLE("vehicle", "Vehicle"), WORK("work", "Work"), OTHER("other", "Other");

    companion object {
        fun of(code: String?) = entries.firstOrNull { it.code == code } ?: OTHER

        private val words: List<Pair<VaultCategory, List<String>>> = listOf(
            // vehicle before IDs: "driving licence" names a vehicle word too, but people file it as an ID
            IDS to listOf("aadhaar", "aadhar", "adhar", "eaadhaar", "pan card", "pancard", "pan_card", "passport", "voter", "epic",
                "driving licence", "driving license", "drivinglicence", "drivinglicense", "licence", "license", "dl ", "id card",
                "identity", "ration card", "birth certificate", "domicile", "caste certificate", "income certificate"),
            VEHICLE to listOf("rc book", "rcbook", "registration certificate", "vehicle", "insurance policy motor", "puc",
                "pollution", "fastag", "challan", "car ", "bike", "scooter", "two wheeler", "motor"),
            EDUCATION to listOf("marksheet", "mark sheet", "marks", "grade card", "gradecard", "admit card", "admit_card", "admitcard",
                "result", "semester", "sem ", "sem_", "degree", "diploma", "certificate", "transcript", "college", "school",
                "university", "class 10", "class 12", "cbse", "icse", "board", "hall ticket", "fee receipt", "fees", "scholarship",
                "migration", "provisional", "makaut", "jee", "neet", "cuet", "gate"),
            MONEY to listOf("bank", "statement", "passbook", "cheque", "upi", "itr", "income tax", "form 16", "form16", "tax",
                "invoice", "receipt", "bill", "salary", "payslip", "pay slip", "loan", "emi", "credit card", "debit card",
                "insurance", "policy", "mutual fund", "demat", "pf ", "epf", "uan", "gst", "rent agreement"),
            HEALTH to listOf("prescription", "report", "lab", "blood", "test result", "covid", "vaccin", "hospital", "clinic",
                "doctor", "medical", "health", "abha", "ayushman", "x-ray", "xray", "scan report", "mri", "discharge"),
            WORK to listOf("offer letter", "offer_letter", "appointment", "joining", "resume", "cv", "experience letter",
                "relieving", "contract", "nda", "employee", "employment", "internship", "work", "office", "project"),
        )

        /** The category a file or document named [name] probably belongs to; [OTHER] when nothing fits. */
        fun guess(name: String): VaultCategory {
            val n = " " + name.lowercase().replace(Regex("[._\\-]+"), " ").replace(Regex("\\s+"), " ") + " "
            for ((cat, list) in words) if (list.any { w -> matches(n, w) }) return cat
            if (n.contains(" pan ")) return IDS
            return OTHER
        }

        /** [w] at the start of a word in [n] (" ... "); a short word (4 letters or fewer) only as a whole word. */
        private fun matches(n: String, w: String): Boolean {
            val k = w.replace('_', ' ').trim()
            return if (k.length <= 4) n.contains(" $k ") else n.contains(" $k")
        }

        /** A friendly name from a file name: no extension, separators as spaces, a leading capital ("Fee receipt Dec"). */
        fun nameFrom(fileName: String?): String? {
            val base = fileName?.substringBeforeLast('.', fileName)?.replace(Regex("[_\\-]+"), " ")?.replace(Regex("\\s+"), " ")?.trim()
            if (base.isNullOrEmpty() || base.all { it.isDigit() || it == ' ' }) return null
            val first = base.substringBefore(' ')
            return (if (first == first.lowercase()) base.replaceFirstChar { it.uppercaseChar() } else base).take(VaultIndex.MAX_LABEL)
        }

        /**
         * The category for a document being named: the guess from the [typed] name when it names one, else the guess
         * from the file name ([fromFile]; photos from the picker have no useful file name, so that is often [OTHER]).
         */
        fun guessWhileNaming(typed: String, fromFile: VaultCategory): VaultCategory =
            guess(typed).takeIf { it != OTHER } ?: fromFile

        /** "1234 5678 9012" -> "XXXX XXXX 9012": an Aadhaar number with only the last four digits shown. */
        fun maskAadhaar(value: String): String? {
            val digits = value.filter { it.isDigit() }
            if (digits.length != 12 || value.any { !it.isDigit() && it != ' ' && it != '-' }) return null
            return "XXXX XXXX " + digits.takeLast(4)
        }

        /** Whether a detail is an Aadhaar number (the label says so, or the document is an Aadhaar card, and 12 digits). */
        fun isAadhaar(label: String, value: String, docName: String): Boolean {
            val l = (label + " " + docName).lowercase()
            return maskAadhaar(value) != null && (l.contains("aadhaar") || l.contains("aadhar") || l.contains("uid"))
        }
    }

    /**
     * The save sheet's category while the user names the document: guessed from the file name at first, guessed again
     * from the name as it is typed ([onNameTyped]) until the user picks a category by hand ([onPicked]); after that,
     * typing never changes it. Pure (VaultCategoryTest).
     */
    class Choice(fileName: String?) {
        private val fromFile = guess(fileName ?: "")
        var current: VaultCategory = fromFile
            private set
        var pickedByHand = false
            private set

        /** The name now reads [typed]; true when the category changed. */
        fun onNameTyped(typed: String): Boolean {
            if (pickedByHand) return false
            val next = guessWhileNaming(typed, fromFile)
            if (next == current) return false
            current = next
            return true
        }

        fun onPicked(c: VaultCategory) {
            pickedByHand = true
            current = c
        }
    }
}
