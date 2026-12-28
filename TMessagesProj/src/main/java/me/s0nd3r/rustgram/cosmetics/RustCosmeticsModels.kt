package me.s0nd3r.rustgram.cosmetics

/**
 * Client-side DTOs mirroring the RustGram Cosmetics Worker (v1) schema.
 */
data class FontAsset(
    val id: String,
    val name: String,
    val tier: String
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
    val reactionStarsMin: Int = 200,
    val giftStarsMin: Int = 250,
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
) {
    // Content from the wire and drafts is immutable. Parse each colour once, outside
    // RecyclerView binding. Zero represents the inherited colour, including for an absent profile.
    val nameColor = parseNameColor(color.trim())
    val nameColor2 = if (nameColor != 0) parseNameColor(color2.trim()) else 0

    /** Publication time and hex casing have no effect on the rendered profile. */
    internal fun sameSelection(other: UserCosmetics?): Boolean = this === other ||
        (other != null && uid == other.uid && font == other.font && avatarShape == other.avatarShape &&
            bannerEffect == other.bannerEffect && nameColor == other.nameColor && nameColor2 == other.nameColor2)

    /** The server may refresh any field between opening the picker and tapping Apply. */
    internal fun applyNameEdit(preview: UserCosmetics, fontChosen: Boolean, colorsChosen: Boolean): UserCosmetics {
        if (preview.uid != uid || !fontChosen && !colorsChosen) return this
        return copy(
            font = if (fontChosen) preview.font else font,
            color = if (colorsChosen) preview.color else color,
            color2 = if (colorsChosen) preview.color2 else color2
        )
    }
}

/** Editor and older drafts also accept bare RRGGBB. The wire format requires a leading '#'. */
internal fun parseNameColor(value: String): Int {
    val offset = if (value.startsWith('#')) 1 else 0
    if (value.length != 6 + offset) return 0
    var rgb = 0
    for (i in offset until value.length) {
        val c = value[i]
        val digit = when (c) {
            in '0'..'9' -> c - '0'
            in 'a'..'f' -> c - 'a' + 10
            in 'A'..'F' -> c - 'A' + 10
            else -> return 0
        }
        rgb = (rgb shl 4) or digit
    }
    return rgb or 0xff000000.toInt()
}

object CosmeticsDefaults {
    val pricing = PricingConfig()

    val catalog = CosmeticsCatalog(
        version = "builtin-v1",
        fonts = listOf(
            FontAsset("default", "Default", "free"),
            FontAsset("geologica", "Geologica", "free"),
            FontAsset("comfortaa", "Comfortaa", "free"),
            FontAsset("console", "JetBrains Mono", "free"),
            FontAsset("google_sans", "Google Sans", "free"),
            FontAsset("unbounded", "Unbounded", "pro"),
            FontAsset("minecraft", "Minecraft", "pro"),
            FontAsset("lora", "Lora", "pro"),
            FontAsset("handwriting", "Caveat", "pro"),
            FontAsset("gg_sans", "Gilroy ExtraBold", "pro"),
            FontAsset("syne", "Roboto ExtraBold", "pro")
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
