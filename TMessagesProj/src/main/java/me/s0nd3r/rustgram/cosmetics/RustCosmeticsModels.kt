package me.s0nd3r.rustgram.cosmetics

/**
 * Client-side DTOs mirroring the RustGram Cosmetics Worker (v1) schema.
 */
data class FontAsset(
    val id: String,
    val name: String,
    val tier: String,
    val key: String = "",
    val url: String = ""
) {
    val isPro: Boolean get() = tier == "pro"
}

data class ColorAsset(
    val id: String,
    val name: String,
    val color: String,
    val color2: String = "",
    val shimmer: Boolean = false,
    val tier: String = "free"
) {
    val isPro: Boolean get() = tier == "pro"
}

data class ShapeAsset(
    val id: String,
    val name: String,
    val tier: String = "free"
) {
    val isPro: Boolean get() = tier == "pro"
}

data class EffectAsset(
    val id: String,
    val name: String,
    val tier: String = "free"
) {
    val isPro: Boolean get() = tier == "pro"
}

data class PricingConfig(
    val minUahEquivalent: Int = 100,
    val starToUahNet: Double = 0.55,
    val reactionStarsMin: Int = 200,
    val giftStarsMin: Int = 250,
    val giftConvertFeeRatio: Double = 0.15,
    val nftFloorStarsMin: Int = 200
)

data class CosmeticsCatalog(
    val version: String,
    val fonts: List<FontAsset>,
    val colors: List<ColorAsset>,
    val shapes: List<ShapeAsset>,
    val effects: List<EffectAsset>,
    val pricing: PricingConfig
)

data class UserCosmetics(
    val uid: Long,
    val font: String = "default",
    val color: String = "",
    val color2: String = "",
    val avatarShape: String = "circle",
    val bannerEffect: String = "none",
    val updatedAt: Long = 0L
)

data class EntitlementStatus(
    val tier: String = "free",
    val source: String = "",
    val verifiedAt: Long = 0L,
    val txRef: String = ""
) {
    val isPro: Boolean get() = tier == "pro"
}

sealed class SaveCosmeticsResult {
    data class Success(val cosmetics: UserCosmetics, val isPro: Boolean) : SaveCosmeticsResult()
    data class Locked(val lockedItems: List<String>) : SaveCosmeticsResult()
    data class Error(val code: Int, val message: String) : SaveCosmeticsResult()
}

data class VerifySupportResult(
    val ok: Boolean,
    val statusCode: Int,
    val error: String = "",
    val entitlement: EntitlementStatus? = null
)

object CosmeticsDefaults {
    val pricing = PricingConfig()

    val catalog = CosmeticsCatalog(
        version = "builtin-v1",
        fonts = listOf(
            FontAsset("default", "Default", "free"),
            FontAsset("geologica", "Geologica", "free"),
            FontAsset("comfortaa", "Comfortaa", "free"),
            FontAsset("console", "Monospace", "free"),
            FontAsset("google_sans", "Google Sans", "free"),
            FontAsset("unbounded", "Unbounded", "pro"),
            FontAsset("minecraft", "Minecraft", "pro"),
            FontAsset("lora", "Lora Serif", "pro"),
            FontAsset("handwriting", "Handwriting", "pro"),
            FontAsset("gg_sans", "Discord Sans", "pro"),
            FontAsset("syne", "Syne Display", "pro")
        ),
        colors = listOf(
            ColorAsset("none", "Default", "", tier = "free"),
            ColorAsset("rust", "Rust", "#F48444", tier = "free"),
            ColorAsset("sky", "Telegram Blue", "#3390EC", tier = "free"),
            ColorAsset("mint", "Mint", "#34C759", tier = "free"),
            ColorAsset("sunset", "Sunset", "#FF6B35", "#F7C948", tier = "pro"),
            ColorAsset("aurora", "Aurora", "#30B0C7", "#5E5CE6", tier = "pro"),
            ColorAsset("sakura", "Sakura", "#FF6B9E", "#C084FC", tier = "pro"),
            ColorAsset("neon", "Cyber", "#00E5FF", "#FF2E93", shimmer = true, tier = "pro"),
            ColorAsset("gold", "Amber Gold", "#FFB020", "#FFE082", shimmer = true, tier = "pro"),
            ColorAsset("custom", "Custom Hex", "#FFFFFF", tier = "pro")
        ),
        shapes = listOf(
            ShapeAsset("circle", "Circle", "free"),
            ShapeAsset("rounded", "Rounded", "free"),
            ShapeAsset("squircle", "Squircle", "free"),
            ShapeAsset("hexagon", "Hexagon", "free"),
            ShapeAsset("diamond", "Diamond", "pro"),
            ShapeAsset("cookie", "Cookie", "pro"),
            ShapeAsset("clover", "Clover", "pro"),
            ShapeAsset("flower", "Flower", "pro"),
            ShapeAsset("burst", "Burst", "pro"),
            ShapeAsset("wave", "Wave", "pro"),
            ShapeAsset("heart", "Heart", "pro"),
            ShapeAsset("arch", "Arch", "pro")
        ),
        effects = listOf(
            EffectAsset("none", "None", "free"),
            EffectAsset("snow", "Snow", "free"),
            EffectAsset("sparks", "Sparks", "pro"),
            EffectAsset("stars", "Stars", "pro"),
            EffectAsset("ash", "Ash", "pro"),
            EffectAsset("petals", "Petals", "pro")
        ),
        pricing = pricing
    )
}
