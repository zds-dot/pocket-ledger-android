package cn.zds.pocketledger

internal fun orderedCategories(available: List<String>, stored: List<String>): List<String> {
    return (stored.filter { it in available } + available).distinct()
}

internal fun moveCategory(ordered: List<String>, name: String, index: Int): List<String> {
    val from = ordered.indexOf(name)
    if (from < 0 || index !in ordered.indices || index == from) return ordered
    return ordered.toMutableList().apply { removeAt(from); add(index, name) }
}
