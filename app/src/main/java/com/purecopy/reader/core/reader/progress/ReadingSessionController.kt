package com.purecopy.reader.core.reader.progress

/** UI-independent guard against progress events emitted during restore or from stale observers. */
class ReadingSessionController(workKey: ReadingWorkKey) {
    var snapshot: ReadingSessionSnapshot = ReadingSessionSnapshot(workKey)
        private set

    fun beginRestore(anchor: ReadingAnchor?): Long {
        check(snapshot.phase == ReadingSessionPhase.LOADING || snapshot.phase == ReadingSessionPhase.SWITCHING)
        val next = snapshot.generation + 1
        snapshot = snapshot.copy(phase = ReadingSessionPhase.RESTORING, generation = next, anchor = anchor)
        return next
    }

    fun activate(generation: Long): Boolean {
        if (snapshot.phase != ReadingSessionPhase.RESTORING || snapshot.generation != generation) return false
        snapshot = snapshot.copy(phase = ReadingSessionPhase.ACTIVE)
        return true
    }

    fun beginModeSwitch(): Long {
        check(snapshot.phase == ReadingSessionPhase.ACTIVE)
        val next = snapshot.generation + 1
        snapshot = snapshot.copy(phase = ReadingSessionPhase.SWITCHING, generation = next)
        return next
    }

    fun acceptProgress(anchor: ReadingAnchor, generation: Long): Boolean {
        if (snapshot.phase != ReadingSessionPhase.ACTIVE || snapshot.generation != generation) return false
        if (snapshot.workKey.contentType == "MANGA" && anchor !is ReadingAnchor.Manga) return false
        if (snapshot.workKey.contentType == "NOVEL" && anchor !is ReadingAnchor.Novel) return false
        snapshot = snapshot.copy(anchor = anchor)
        return true
    }

    fun beginClosing(): ReadingAnchor? {
        if (snapshot.phase != ReadingSessionPhase.CLOSING) snapshot = snapshot.copy(phase = ReadingSessionPhase.CLOSING)
        return snapshot.anchor
    }
}
