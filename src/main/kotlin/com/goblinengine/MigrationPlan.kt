package com.goblinengine

/** Only consecutive forward migrations are supported. */
data class MigrationStep<T>(val from: Int, val to: Int, val apply: (T) -> Unit) {
    init { require(from > 0 && to > from && to - from == 1) }
}
class MigrationPlan<T>(steps: List<MigrationStep<T>>) {
    private val byVersion = steps.associateBy { it.from }
    init { require(byVersion.size == steps.size) { "Duplicate migration step" } }
    fun route(from: Int, to: Int): List<MigrationStep<T>> {
        require(from > 0 && to >= from)
        require(to.toLong() - from <= byVersion.size) { "Missing migration path" }
        return (from until to).map { version ->
            requireNotNull(byVersion[version]) { "Missing migration from version " + version }
        }
    }
}
