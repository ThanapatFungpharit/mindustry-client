package mindustry.client.ui

object FeatureFilter {
    /** Keeps only headings that have at least one line matching [filter], plus those matching lines. Header comments are dropped when filtering. */
    fun filter(text: String, filter: String): String {
        if (filter.isBlank()) return text
        val sections = ArrayList<Pair<String, ArrayList<String>>>()
        for (line in text.lines()) {
            if (line.startsWith("# ")) sections += line to ArrayList()
            else if (line.startsWith(" * ")) sections.lastOrNull()?.second?.add(line)
        }
        return sections.mapNotNull { (heading, items) ->
            val headingMatches = heading.contains(filter, true)
            val kept = if (headingMatches) items else items.filter { it.contains(filter, true) }
            if (kept.isEmpty() && !headingMatches) null else (listOf(heading) + kept).joinToString("\n")
        }.joinToString("\n")
    }
}
