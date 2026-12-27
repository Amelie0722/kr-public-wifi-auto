package com.krwifi.auto

import android.graphics.RectF
import kotlin.math.max

/** Image-native normalized rectangle (0f..1f relative to original 1080x1920 artwork). */
data class NormRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
) {
    fun mapToView(
        viewW: Float,
        viewH: Float,
        srcW: Float,
        srcH: Float,
        out: RectF
    ): RectF {
        if (viewW <= 0f || viewH <= 0f || srcW <= 0f || srcH <= 0f) {
            out.setEmpty()
            return out
        }
        val scale = max(viewW / srcW, viewH / srcH)
        val dx = (viewW - srcW * scale) * 0.5f
        val dy = (viewH - srcH * scale) * 0.5f
        out.set(
            dx + left * srcW * scale,
            dy + top * srcH * scale,
            dx + right * srcW * scale,
            dy + bottom * srcH * scale
        )
        return out
    }
}

data class SubwayLineSpec(
    val id: String,
    val title: String,
    val shortBadge: String,
    val safeBadge: String,
    val color: Int
)

data class StageManifest(
    val skinId: String,
    val isUnderground: Boolean,
    val previewFocusY: Float,
    val sourceWidth: Float,
    val sourceHeight: Float,
    val dayOpenDrawable: String,
    val nightOpenDrawable: String,
    val dayTunnelDrawable: String,
    val nightTunnelDrawable: String,
    val dayPsdDrawable: String,
    val nightPsdDrawable: String,
    val dayForegroundDrawable: String,
    val nightForegroundDrawable: String,
    val trainSpriteDrawable: String,
    val openingRect: NormRect,
    val headerAccentRect: NormRect,
    val routeSlotRect: NormRect,
    val leftStripeRect: NormRect,
    val rightStripeRect: NormRect,
    val signboardRect: NormRect,
    val signboardBarRect: NormRect,
    val signboardPillRect: NormRect,
    val psdSafetyBandLocalTop: Float,
    val psdSafetyBandLocalBottom: Float,
    val spriteBandTopRatio: Float,
    val spriteBandBottomRatio: Float
)

object SubwayLinePalette {
    val all: List<SubwayLineSpec> = listOf(
        SubwayLineSpec("line1", "1호선", "1호선", "1", 0xFF0052A4.toInt()),
        SubwayLineSpec("line2", "2호선", "2호선", "2", 0xFF00A84D.toInt()),
        SubwayLineSpec("line3", "3호선", "3호선", "3", 0xFFEF7C1C.toInt()),
        SubwayLineSpec("line4", "4호선", "4호선", "4", 0xFF00A5DE.toInt()),
        SubwayLineSpec("line5", "5호선", "5호선", "5", 0xFF996CAC.toInt()),
        SubwayLineSpec("line6", "6호선", "6호선", "6", 0xFFCD7C2F.toInt()),
        SubwayLineSpec("line7", "7호선", "7호선", "7", 0xFF747F00.toInt()),
        SubwayLineSpec("line8", "8호선", "8호선", "8", 0xFFE6186C.toInt()),
        SubwayLineSpec("line9", "9호선", "9호선", "9", 0xFFBDB092.toInt()),
        SubwayLineSpec("shinbundang", "신분당선", "신분당", "DX", 0xFFD4003B.toInt()),
        SubwayLineSpec("arex", "공항철도", "공항", "AR", 0xFF0090D2.toInt()),
        SubwayLineSpec("gtxa", "GTX-A", "GTX-A", "GA", 0xFF9A6292.toInt())
    )

    private val byId: Map<String, SubwayLineSpec> = all.associateBy { it.id }

    fun byId(id: String?): SubwayLineSpec = byId[id] ?: all[1]
}

object StageLayoutSpecs {
    private val EMPTY_RECT = NormRect(0f, 0f, 0f, 0f)

    // 1. Subway (Industrial-Metal 9-asset vertical slice; routeSlotRect raised cleanly to dead-center of white plaque)
    val SUBWAY_MANIFEST = StageManifest(
        skinId = "subway",
        isUnderground = true,
        previewFocusY = 0.525f,
        sourceWidth = 1080f,
        sourceHeight = 1920f,
        dayOpenDrawable = "stage_subway_open_day",
        nightOpenDrawable = "stage_subway_open_night",
        dayTunnelDrawable = "stage_subway_tunnel_day",
        nightTunnelDrawable = "stage_subway_tunnel_night",
        dayPsdDrawable = "stage_subway_psd_day",
        nightPsdDrawable = "stage_subway_psd_night",
        dayForegroundDrawable = "stage_subway_fg_day",
        nightForegroundDrawable = "stage_subway_fg_night",
        trainSpriteDrawable = "sprite_train_subway_cars",
        openingRect = NormRect(0.1839f, 0.3043f, 0.8148f, 0.8073f),
        headerAccentRect = NormRect(0.1614f, 0.2932f, 0.8386f, 0.2984f),
        routeSlotRect = NormRect(0.3598f, 0.3910f, 0.6389f, 0.4450f),
        leftStripeRect = NormRect(0.0000f, 0.6429f, 0.1283f, 0.6682f),
        rightStripeRect = NormRect(0.8704f, 0.6429f, 1.0000f, 0.6682f),
        signboardRect = NormRect(0.2937f, 0.4635f, 0.7063f, 0.5156f),
        signboardBarRect = NormRect(0.2937f, 0.4821f, 0.7063f, 0.4970f),
        signboardPillRect = NormRect(0.4021f, 0.4740f, 0.5979f, 0.5052f),
        psdSafetyBandLocalTop = 0.5148f,
        psdSafetyBandLocalBottom = 0.5621f,
        spriteBandTopRatio = 0.688f,
        spriteBandBottomRatio = 0.777f
    )

    // 2. Main Idle Lounge (Seoul Han River panoramic lounge; openingRect = brushed-silver wireless hub)
    val OPEN_LOUNGE_MANIFEST = StageManifest(
        skinId = "open",
        isUnderground = false,
        previewFocusY = 0.610f,
        sourceWidth = 1080f,
        sourceHeight = 1920f,
        dayOpenDrawable = "stage_open_day",
        nightOpenDrawable = "stage_open_night",
        dayTunnelDrawable = "stage_open_day",
        nightTunnelDrawable = "stage_open_night",
        dayPsdDrawable = "",
        nightPsdDrawable = "",
        dayForegroundDrawable = "",
        nightForegroundDrawable = "",
        trainSpriteDrawable = "",
        openingRect = NormRect(0.3860f, 0.6900f, 0.6140f, 0.7540f),
        headerAccentRect = EMPTY_RECT,
        routeSlotRect = NormRect(0.3860f, 0.6900f, 0.6140f, 0.7540f),
        leftStripeRect = EMPTY_RECT,
        rightStripeRect = EMPTY_RECT,
        signboardRect = EMPTY_RECT,
        signboardBarRect = EMPTY_RECT,
        signboardPillRect = EMPTY_RECT,
        psdSafetyBandLocalTop = 0.5f,
        psdSafetyBandLocalBottom = 0.55f,
        spriteBandTopRatio = 0.7f,
        spriteBandBottomRatio = 0.8f
    )

    // 3. High-Speed Rail (KTX/SRT cabin; openingRect = panoramic window, routeSlotRect = overhead dark-glass LED display)
    val RAIL_KTX_MANIFEST = StageManifest(
        skinId = "rail",
        isUnderground = false,
        previewFocusY = 0.530f,
        sourceWidth = 1080f,
        sourceHeight = 1920f,
        dayOpenDrawable = "stage_rail_day",
        nightOpenDrawable = "stage_rail_night",
        dayTunnelDrawable = "stage_rail_day",
        nightTunnelDrawable = "stage_rail_night",
        dayPsdDrawable = "",
        nightPsdDrawable = "",
        dayForegroundDrawable = "",
        nightForegroundDrawable = "",
        trainSpriteDrawable = "",
        openingRect = NormRect(0.0880f, 0.5120f, 0.9120f, 0.7840f),
        headerAccentRect = EMPTY_RECT,
        routeSlotRect = NormRect(0.2030f, 0.2780f, 0.7930f, 0.3100f),
        leftStripeRect = EMPTY_RECT,
        rightStripeRect = EMPTY_RECT,
        signboardRect = EMPTY_RECT,
        signboardBarRect = EMPTY_RECT,
        signboardPillRect = EMPTY_RECT,
        psdSafetyBandLocalTop = 0.5f,
        psdSafetyBandLocalBottom = 0.55f,
        spriteBandTopRatio = 0.7f,
        spriteBandBottomRatio = 0.8f
    )

    // 4. Specialty Cafe Bar (openingRect = white ceramic cup, routeSlotRect = blank framed wall signboard)
    val CAFE_BAR_MANIFEST = StageManifest(
        skinId = "cafe",
        isUnderground = false,
        previewFocusY = 0.540f,
        sourceWidth = 1080f,
        sourceHeight = 1920f,
        dayOpenDrawable = "stage_cafe_day",
        nightOpenDrawable = "stage_cafe_night",
        dayTunnelDrawable = "stage_cafe_day",
        nightTunnelDrawable = "stage_cafe_night",
        dayPsdDrawable = "",
        nightPsdDrawable = "",
        dayForegroundDrawable = "",
        nightForegroundDrawable = "",
        trainSpriteDrawable = "",
        openingRect = NormRect(0.4150f, 0.7480f, 0.5780f, 0.8180f),
        headerAccentRect = EMPTY_RECT,
        routeSlotRect = NormRect(0.3120f, 0.3430f, 0.6960f, 0.4790f),
        leftStripeRect = EMPTY_RECT,
        rightStripeRect = EMPTY_RECT,
        signboardRect = EMPTY_RECT,
        signboardBarRect = EMPTY_RECT,
        signboardPillRect = EMPTY_RECT,
        psdSafetyBandLocalTop = 0.5f,
        psdSafetyBandLocalBottom = 0.55f,
        spriteBandTopRatio = 0.7f,
        spriteBandBottomRatio = 0.8f
    )

    // 5. Public Glass Atrium (openingRect = central vertical digital kiosk screen)
    val PUBLIC_ATRIUM_MANIFEST = StageManifest(
        skinId = "public",
        isUnderground = false,
        previewFocusY = 0.600f,
        sourceWidth = 1080f,
        sourceHeight = 1920f,
        dayOpenDrawable = "stage_public_day",
        nightOpenDrawable = "stage_public_night",
        dayTunnelDrawable = "stage_public_day",
        nightTunnelDrawable = "stage_public_night",
        dayPsdDrawable = "",
        nightPsdDrawable = "",
        dayForegroundDrawable = "",
        nightForegroundDrawable = "",
        trainSpriteDrawable = "",
        openingRect = NormRect(0.3950f, 0.5180f, 0.6060f, 0.7280f),
        headerAccentRect = EMPTY_RECT,
        routeSlotRect = NormRect(0.3950f, 0.5180f, 0.6060f, 0.7280f),
        leftStripeRect = EMPTY_RECT,
        rightStripeRect = EMPTY_RECT,
        signboardRect = EMPTY_RECT,
        signboardBarRect = EMPTY_RECT,
        signboardPillRect = EMPTY_RECT,
        psdSafetyBandLocalTop = 0.5f,
        psdSafetyBandLocalBottom = 0.55f,
        spriteBandTopRatio = 0.7f,
        spriteBandBottomRatio = 0.8f
    )

    fun forSkin(skinId: String): StageManifest? = when (skinId) {
        "subway" -> SUBWAY_MANIFEST
        "open" -> OPEN_LOUNGE_MANIFEST
        "rail" -> RAIL_KTX_MANIFEST
        "cafe" -> CAFE_BAR_MANIFEST
        "public" -> PUBLIC_ATRIUM_MANIFEST
        else -> null
    }
}
