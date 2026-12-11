package dev.tongyu.bilifilter.engine

/** Owned by a single live feed. Each delivered batch is evaluated exactly once. */
class CircuitBreaker {
    enum class Decision { NONE, LOAD_MORE, TRIP }

    private var consecutiveLoads = 0
    private var tripped = false

    @Synchronized
    fun afterBatch(scene: Scene, available: Int, maxAutoLoads: Int = 3): Decision {
        // A negative value means the queue count could not be determined safely.
        if (tripped || available < 0) return Decision.NONE
        if (available >= scene.minimumAvailable) {
            consecutiveLoads = 0
            return Decision.NONE
        }
        if (consecutiveLoads >= maxAutoLoads.coerceIn(1, 3)) {
            tripped = true
            return Decision.TRIP
        }
        consecutiveLoads++
        return Decision.LOAD_MORE
    }

    @Synchronized
    fun clearStreak() {
        consecutiveLoads = 0
    }

    @Synchronized
    fun manualInteraction() {
        consecutiveLoads = 0
        tripped = false
    }
}
