package me.s0nd3r.rustgram.pet

import java.util.WeakHashMap

/**
 * Shared budget restricting simultaneously animating PixelPetViews so the
 * Performance -> "Max concurrent animations" setting genuinely bounds CPU/GPU work.
 */
object PetAnimationLimiter {
    private val lock = Any()
    private val active = WeakHashMap<Any, Boolean>()

    fun tryAcquire(token: Any, maxConcurrent: Int): Boolean {
        val cap = maxConcurrent.coerceIn(1, 24)
        synchronized(lock) {
            if (active.containsKey(token)) return true
            if (active.size >= cap) return false
            active[token] = true
            return true
        }
    }

    fun release(token: Any) {
        synchronized(lock) {
            active.remove(token)
        }
    }

    fun activeCount(): Int = synchronized(lock) { active.size }
}

/**
 * Universal frame & state machine controller for any PetDefinition.
 * Strictly plays only real states declared in pet.supportedStates.
 */
class PetAnimationController(
    pet: PetDefinition,
    private val preferMini: Boolean = false
) {
    var pet: PetDefinition = pet
        private set

    var state: PetAnimState = pickInitialState(pet)
        private set

    private var frameIndex: Int = 0
    private var elapsedMs: Long = 0L
    private var oneShotRemainingMs: Long = 0L
    private var returnState: PetAnimState = PetAnimState.IDLE
    private var autoCycleElapsedMs: Long = 0L

    var animationsEnabled: Boolean = true
    var speed: PetAnimSpeed = PetAnimSpeed.STANDARD
    var allowExtraAnimations: Boolean = true
    var reduceMotion: Boolean = false
    var ecoMode: Boolean = false

    fun setPet(newPet: PetDefinition, requestedState: PetAnimState? = null) {
        val samePet = pet.id == newPet.id
        pet = newPet
        val target = when {
            requestedState != null -> resolveSupportedState(requestedState)
            samePet -> resolveSupportedState(state)
            else -> pickInitialState(newPet)
        }
        if (!samePet || target != state) {
            state = target
            frameIndex = 0
            elapsedMs = 0L
            oneShotRemainingMs = 0L
            autoCycleElapsedMs = 0L
        }
    }

    fun setState(requested: PetAnimState, durationMs: Long = 0L, fallbackAfter: PetAnimState = PetAnimState.IDLE) {
        val next = resolveSupportedState(requested)
        if (state != next) {
            state = next
            frameIndex = 0
            elapsedMs = 0L
        }
        if (durationMs > 0L) {
            oneShotRemainingMs = durationMs
            returnState = resolveSupportedState(fallbackAfter)
        } else {
            oneShotRemainingMs = 0L
        }
    }

    /** Trigger a short happy/love reaction (on tap). Does nothing if unsupported. */
    fun triggerReaction() {
        val reaction = when {
            allowExtraAnimations && pet.supports(PetAnimState.LOVE) && ((System.nanoTime() and 1L) == 1L) -> PetAnimState.LOVE
            pet.supports(PetAnimState.HAPPY) -> PetAnimState.HAPPY
            pet.supports(PetAnimState.BLINK) -> PetAnimState.BLINK
            else -> PetAnimState.IDLE
        }
        setState(reaction, durationMs = 1800L, fallbackAfter = pickInitialState(pet))
    }

    fun currentFrames(): List<PetSpriteFrame> {
        val set = pet.spriteSetFor(preferMini)
        return set.frames[state]
            ?: set.frames[PetAnimState.IDLE]
            ?: set.frames.values.first()
    }

    fun currentFrame(): PetSpriteFrame {
        val frames = currentFrames()
        if (frames.isEmpty()) return pet.spriteSetFor(preferMini).frames.values.first().first()
        return frames[frameIndex.coerceIn(0, frames.lastIndex)]
    }

    /**
     * Advances animation clock by dtMs.
     * Returns true if the visible frame changed and a redraw is needed.
     */
    fun advance(dtMs: Long): Boolean {
        if (!animationsEnabled || reduceMotion || dtMs <= 0L) {
            return false
        }
        val clampedDt = dtMs.coerceAtMost(120L)
        val effMul = speed.multiplier * (if (ecoMode) 0.7f else 1.0f)
        val scaledDt = (clampedDt * effMul).toLong().coerceAtLeast(1L)

        var changed = false

        if (oneShotRemainingMs > 0L) {
            oneShotRemainingMs -= clampedDt
            if (oneShotRemainingMs <= 0L) {
                oneShotRemainingMs = 0L
                if (state != returnState) {
                    state = returnState
                    frameIndex = 0
                    elapsedMs = 0L
                    changed = true
                }
            }
        } else if (allowExtraAnimations && !ecoMode && state == PetAnimState.IDLE && pet.supports(PetAnimState.BLINK)) {
            autoCycleElapsedMs += clampedDt
            if (autoCycleElapsedMs >= 3200L) {
                autoCycleElapsedMs = 0L
                setState(PetAnimState.BLINK, durationMs = 300L, fallbackAfter = PetAnimState.IDLE)
                return true
            }
        }

        val frames = currentFrames()
        if (frames.size <= 1) {
            if (frameIndex != 0) {
                frameIndex = 0
                return true
            }
            return changed
        }

        val cur = frames[frameIndex.coerceIn(0, frames.lastIndex)]
        val frameDur = cur.durationMs.coerceAtLeast(40).toLong()
        elapsedMs += scaledDt
        while (elapsedMs >= frameDur) {
            elapsedMs -= frameDur
            frameIndex = (frameIndex + 1) % frames.size
            changed = true
        }
        return changed
    }

    /** Recommended delay in ms before next tick so we never spin unnecessarily at 120/144Hz. */
    fun nextTickDelayMs(): Long {
        if (!animationsEnabled || reduceMotion) return 0L
        val frames = currentFrames()
        if (frames.size <= 1) {
            return if (allowExtraAnimations && !ecoMode && state == PetAnimState.IDLE && pet.supports(PetAnimState.BLINK)) {
                (3200L - autoCycleElapsedMs).coerceIn(100L, 600L)
            } else {
                0L
            }
        }
        val cur = frames[frameIndex.coerceIn(0, frames.lastIndex)]
        val effMul = speed.multiplier * (if (ecoMode) 0.7f else 1.0f)
        val remaining = ((cur.durationMs - elapsedMs) / effMul).toLong()
        val floor = if (ecoMode) 90L else 32L
        return remaining.coerceIn(floor, 450L)
    }

    private fun pickInitialState(p: PetDefinition): PetAnimState {
        return when {
            p.supports(PetAnimState.BLINK) && !ecoMode && allowExtraAnimations -> PetAnimState.BLINK
            p.supports(PetAnimState.IDLE) -> PetAnimState.IDLE
            else -> p.supportedStates.firstOrNull() ?: PetAnimState.IDLE
        }
    }

    private fun resolveSupportedState(requested: PetAnimState): PetAnimState {
        if (pet.supports(requested)) return requested
        // Honest fallback: never fabricate missing animations.
        return when {
            pet.supports(PetAnimState.IDLE) -> PetAnimState.IDLE
            else -> pet.supportedStates.firstOrNull() ?: PetAnimState.IDLE
        }
    }
}
