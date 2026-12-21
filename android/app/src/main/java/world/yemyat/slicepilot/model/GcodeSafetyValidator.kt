package world.yemyat.slicepilot.model

import world.yemyat.slicepilot.AppStrings
import world.yemyat.slicepilot.R
import kotlin.math.roundToInt

enum class GcodeSafetySeverity {
    WARNING,
    CRITICAL,
}

data class GcodeSafetyWarning(
    val severity: GcodeSafetySeverity,
    val title: String,
    val detail: String,
)

/**
 * Pure static pre-print safety checks over a parsed [GcodePreview] and the active printer's
 * build volume and thermal limits. Catches out-of-bounds toolpaths, extreme temperatures,
 * missing heat commands, or empty/corrupt G-code before upload.
 */
object GcodeSafetyValidator {
    private const val BOUNDS_TOLERANCE_MM = 2.0f
    private const val MIN_PLAUSIBLE_NOZZLE_C = 150f
    const val DEFAULT_MAX_NOZZLE_C = 320f
    const val DEFAULT_MAX_BED_C = 120f

    fun validate(
        preview: GcodePreview,
        bedWidthMm: Float? = null,
        bedDepthMm: Float? = null,
        bedHeightMm: Float? = null,
        maxNozzleTempC: Float = DEFAULT_MAX_NOZZLE_C,
        maxBedTempC: Float = DEFAULT_MAX_BED_C,
    ): List<GcodeSafetyWarning> {
        val out = ArrayList<GcodeSafetyWarning>()

        if (preview.layers.isEmpty()) {
            out.add(
                GcodeSafetyWarning(
                    severity = GcodeSafetySeverity.CRITICAL,
                    title = AppStrings.get(R.string.sys_safety_no_layers_title),
                    detail = AppStrings.get(R.string.sys_safety_no_layers_detail),
                ),
            )
            return out
        }

        val metrics = preview.safetyMetrics

        // Build-volume bounds checks (only when a printer profile volume is known).
        if (bedWidthMm != null && bedDepthMm != null && bedWidthMm > 0f && bedDepthMm > 0f) {
            val outX = preview.minX < -BOUNDS_TOLERANCE_MM || preview.maxX > bedWidthMm + BOUNDS_TOLERANCE_MM
            val outY = preview.minY < -BOUNDS_TOLERANCE_MM || preview.maxY > bedDepthMm + BOUNDS_TOLERANCE_MM
            if (outX || outY) {
                val axes =
                    buildList {
                        if (outX) {
                            add(
                                AppStrings.get(
                                    R.string.sys_safety_axis_out,
                                    "X",
                                    preview.minX.roundToInt(),
                                    preview.maxX.roundToInt(),
                                    bedWidthMm.roundToInt(),
                                ),
                            )
                        }
                        if (outY) {
                            add(
                                AppStrings.get(
                                    R.string.sys_safety_axis_out,
                                    "Y",
                                    preview.minY.roundToInt(),
                                    preview.maxY.roundToInt(),
                                    bedDepthMm.roundToInt(),
                                ),
                            )
                        }
                    }.joinToString(", ")
                out.add(
                    GcodeSafetyWarning(
                        severity = GcodeSafetySeverity.CRITICAL,
                        title = AppStrings.get(R.string.sys_safety_exceeds_plate_title),
                        detail = axes,
                    ),
                )
            }
        }
        if (bedHeightMm != null && bedHeightMm > 0f && preview.maxZ > bedHeightMm + BOUNDS_TOLERANCE_MM) {
            out.add(
                GcodeSafetyWarning(
                    severity = GcodeSafetySeverity.CRITICAL,
                    title = AppStrings.get(R.string.sys_safety_exceeds_height_title),
                    detail =
                        AppStrings.get(
                            R.string.sys_safety_exceeds_height_detail,
                            String.format("%.1f", preview.maxZ),
                            bedHeightMm.roundToInt(),
                        ),
                ),
            )
        }

        // Thermal checks.
        val nozzleMax = metrics.maxNozzleTempC
        if (nozzleMax != null) {
            if (nozzleMax > maxNozzleTempC) {
                out.add(
                    GcodeSafetyWarning(
                        severity = GcodeSafetySeverity.CRITICAL,
                        title = AppStrings.get(R.string.sys_safety_nozzle_high_title),
                        detail =
                            AppStrings.get(
                                R.string.sys_safety_temp_over_detail,
                                nozzleMax.roundToInt(),
                                maxNozzleTempC.roundToInt(),
                            ),
                    ),
                )
            } else if (nozzleMax < MIN_PLAUSIBLE_NOZZLE_C) {
                out.add(
                    GcodeSafetyWarning(
                        severity = GcodeSafetySeverity.WARNING,
                        title = AppStrings.get(R.string.sys_safety_nozzle_low_title),
                        detail = AppStrings.get(R.string.sys_safety_nozzle_low_detail, nozzleMax.roundToInt()),
                    ),
                )
            }
        } else if (!metrics.hasStartMacro) {
            out.add(
                GcodeSafetyWarning(
                    severity = GcodeSafetySeverity.WARNING,
                    title = AppStrings.get(R.string.sys_safety_no_heat_title),
                    detail = AppStrings.get(R.string.sys_safety_no_heat_detail),
                ),
            )
        }

        val bedMax = metrics.maxBedTempC
        if (bedMax != null && bedMax > maxBedTempC) {
            out.add(
                GcodeSafetyWarning(
                    severity = GcodeSafetySeverity.CRITICAL,
                    title = AppStrings.get(R.string.sys_safety_bed_high_title),
                    detail = AppStrings.get(R.string.sys_safety_temp_over_detail, bedMax.roundToInt(), maxBedTempC.roundToInt()),
                ),
            )
        }

        if (metrics.malformedCoordCount > 0) {
            out.add(
                GcodeSafetyWarning(
                    severity = GcodeSafetySeverity.WARNING,
                    title = AppStrings.get(R.string.sys_safety_malformed_title),
                    detail =
                        AppStrings.plural(
                            R.plurals.sys_safety_malformed_detail,
                            metrics.malformedCoordCount,
                            metrics.malformedCoordCount,
                        ),
                ),
            )
        }

        return out
    }
}
