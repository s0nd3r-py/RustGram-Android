package me.s0nd3r.rustgram.pet

/**
 * Supported animation states derived strictly from real sprite assets.
 * Missing states are never simulated with random frame swaps.
 */
enum class PetAnimState(val key: String) {
    IDLE("idle"),
    BLINK("blink"),
    WALK("walk"),
    SLEEP("sleep"),
    HAPPY("happy"),
    EATING("eating"),
    JUMP("jump"),
    LOVE("love"),
    TEAR("tear");

    companion object {
        fun fromKey(raw: String): PetAnimState? = values().firstOrNull { it.key == raw }
    }
}

enum class PetAnimSpeed(val id: Int, val multiplier: Float) {
    STANDARD(0, 1.0f),
    SLOW(1, 0.65f),
    FAST(2, 1.5f);

    companion object {
        fun fromId(id: Int): PetAnimSpeed = values().firstOrNull { it.id == id } ?: STANDARD
    }
}

/** Single merged horizontal pixel run inside a sprite frame. */
data class PetPixelSpan(
    val x: Int,
    val y: Int,
    val w: Int,
    val argb: Int
)

/**
 * Immutable frame with anchor offset (ax, ay) so overlay pixels (hearts/sparkles)
 * never shift the pet's base body box between animation states.
 */
data class PetSpriteFrame(
    val width: Int,
    val height: Int,
    val anchorX: Int,
    val anchorY: Int,
    val durationMs: Int,
    val offsetY: Int,
    val spans: Array<PetPixelSpan>
) {
    override fun equals(other: Any?): Boolean = this === other
    override fun hashCode(): Int = System.identityHashCode(this)
}

data class PetSpriteSet(
    val baseWidth: Int,
    val baseHeight: Int,
    val frames: Map<PetAnimState, List<PetSpriteFrame>>
)

data class PetDefinition(
    val id: String,
    val nameKey: String,
    val descKey: String,
    val defaultName: String,
    val defaultDesc: String,
    val assetVersion: Int,
    val available: Boolean,
    val isDefault: Boolean,
    val source: String,
    val accentColor: Int,
    val purr: String,
    val supportedStates: Set<PetAnimState>,
    val big: PetSpriteSet,
    val mini: PetSpriteSet
) {
    fun spriteSetFor(preferMini: Boolean): PetSpriteSet = if (preferMini) mini else big

    fun supports(state: PetAnimState): Boolean =
        state in supportedStates && big.frames[state]?.isNotEmpty() == true
}

data class UserPetSettings(
    val userId: Long,
    val petId: String,
    val petEnabled: Boolean,
    val updatedAt: Long,
    val version: Int
) {
    companion object {
        fun defaultFor(userId: Long): UserPetSettings = UserPetSettings(
            userId = userId,
            petId = PetRegistry.DEFAULT_PET_ID,
            petEnabled = true,
            updatedAt = 0L,
            version = 0
        )
    }
}

enum class PetSyncState {
    IDLE,
    LOADING,
    SAVING,
    SYNCING,
    SYNCED,
    OFFLINE,
    ERROR
}
