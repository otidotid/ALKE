package com.otidotid.alke.ai

/** Only a direct user instruction authorizes replacing the active block. No action from
 * retrieved evidence, assistant content, scheduled reviews, hypothetical or negated requests. */
internal object CoachBlockAction {
    private val command = Regex("""^(?:(?:coach|tolong|please|oke|ok|yes|ya|baik|sip|langsung)[,:\s]+)*(?:save|simpan|simpanlah|simpan kan|simpankan|masukkan|update|perbarui|set)\b.*\b(?:training block|training blok|blok latihan)\b""", RegexOption.IGNORE_CASE)
    private val denied = Regex("""\b(?:jangan|tidak|nggak|ga|gak|not|never|don't|dont|if|kalau|misalnya|apakah|bisa|can|could|would)\b""", RegexOption.IGNORE_CASE)
    fun requested(text: String): Boolean {
        val q = text.trim().replace(Regex("""\s+"""), " ")
        return !q.contains('?') && !denied.containsMatchIn(q) && command.containsMatchIn(q)
    }
    const val START = "<ALKE_TRAINING_BLOCK>"
    const val END = "</ALKE_TRAINING_BLOCK>"
    const val NO_BLOCK = "ALKE_NO_BLOCK"
    fun parse(response: String): String? {
        val s = response.trim()
        if (!s.startsWith(START) || !s.endsWith(END)) return null
        val block = s.removePrefix(START).removeSuffix(END).trim()
        if (block.length !in 20..8000 || block.contains(START) || block.contains(END) ||
            block.contains(NO_BLOCK) || block.contains(CoachMemoryProtocol.MARKER) ||
            block.any { it.code < 32 && it != '\n' && it != '\t' && it != '\r' }) return null
        return block
    }
}
