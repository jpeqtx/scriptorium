package jp.vwe.editor

/**
 * Bidirectional links (spec item B15). A direct port of
 * tests/links_test.py (battery passing). Manuscripts refer to
 * glossary terms and to each other with [[名前]]; this extracts
 * the links, resolves them, and computes backlinks across the
 * manuscript corpus.
 */
object Links {

    private val linkPattern = Regex("""\[\[([^\[\]\n]{1,80})\]\]""")

    /** (target, lineIndex) in order of appearance. */
    fun extractLinks(text: String): List<Pair<String, Int>> {
        val out = ArrayList<Pair<String, Int>>()
        val lines = text.split("\n")
        for ((i, line) in lines.withIndex()) {
            for (m in linkPattern.findAll(line)) {
                val target = m.groupValues[1].trim()
                if (target.isNotEmpty()) out.add(target to i)
            }
        }
        return out
    }

    fun uniqueTargets(text: String): List<String> {
        val seen = ArrayList<String>()
        for ((target, _) in extractLinks(text)) {
            if (target !in seen) seen.add(target)
        }
        return seen
    }

    /** (sourceName, lineIndex) of manuscripts linking to [name];
     *  a manuscript's links to itself do not count. */
    fun backlinks(corpus: Map<String, String>, name: String): List<Pair<String, Int>> {
        val out = ArrayList<Pair<String, Int>>()
        for ((source, text) in corpus) {
            if (source == name) continue
            for ((target, line) in extractLinks(text)) {
                if (target == name) out.add(source to line)
            }
        }
        return out
    }

    /** "glossary" | "manuscript" | "missing" */
    fun resolve(
        target: String,
        glossaryTerms: Set<String>,
        manuscriptNames: Set<String>
    ): String {
        return when {
            target in glossaryTerms -> "glossary"
            target in manuscriptNames -> "manuscript"
            else -> "missing"
        }
    }
}
