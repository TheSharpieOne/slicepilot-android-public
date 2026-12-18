package world.yemyat.slicepilot.model

/**
 * Matches a connected printer's reported model/name/protocol against the bundled OrcaSlicer
 * machine profile catalog without trapping non-Elegoo printers on a hardcoded Elegoo fallback.
 */
object PrinterProfileMatcher {
    private val SINGLE_NOZZLE_REGEX = Regex("(?<![+.\\d])(\\d+\\.\\d+)\\s+nozzle", RegexOption.IGNORE_CASE)
    private val TRAILING_NOZZLE_SUFFIX_REGEX =
        Regex("\\s*\\(?\\d+\\.\\d+(?:\\+\\d+\\.\\d+|c)?\\s+nozzle\\)?\\s*$", RegexOption.IGNORE_CASE)

    private val GENERIC_MODEL_EXACT =
        setOf(
            "klipper",
            "moonraker",
            "klipper (moonraker)",
            "klipper moonraker",
            "octoprint",
            "marlin",
            "generic",
            "unknown",
            "printer",
            "3d printer",
            "lan printer",
            "bambu",
            "bambu lab",
            "creality",
            "creality os",
            "prusa",
            "prusalink",
            "flashforge",
            "anycubic",
            "elegoo",
            "snapmaker",
        )

    /** Extract a standalone nozzle diameter (e.g. "0.4", "0.25") from a machine profile name. */
    fun extractNozzleSize(profileName: String): String? =
        SINGLE_NOZZLE_REGEX.find(profileName)?.groupValues?.get(1)

    /** Strip the trailing nozzle token to recover the base printer model family name. */
    fun profileModelFamily(profileName: String): String? {
        val stripped = TRAILING_NOZZLE_SUFFIX_REGEX.replace(profileName, "").trim()
        return stripped.takeIf { it.isNotEmpty() && it != profileName.trim() }
    }

    /** True when [model] is blank or only names a generic transport/protocol rather than a machine. */
    fun isGenericModel(model: String): Boolean {
        val clean = normalizeText(model)
        return clean.isEmpty() || clean in GENERIC_MODEL_EXACT
    }

    /**
     * Strict matches in [catalog] for a printer's [model] (falling back to [name] when [model] is
     * generic, e.g. a Snapmaker U1 discovered over Moonraker whose model is "Klipper (Moonraker)"
     * while its name is "Snapmaker U1"). Returns an empty list when no bundled machine matches.
     */
    fun strictMatches(
        model: String,
        catalog: List<String>,
        name: String = "",
    ): List<String> {
        if (catalog.isEmpty()) return emptyList()
        val candidates =
            buildList {
                if (!isGenericModel(model)) add(model)
                if (!isGenericModel(name) && !name.equals(model, ignoreCase = true)) add(name)
            }
        for (raw in candidates) {
            val matched = matchSingleQuery(raw, catalog)
            if (matched.isNotEmpty()) return matched
        }
        return emptyList()
    }

    /**
     * Available single-nozzle diameters for a connected printer, sorted numerically.
     * Falls back to [currentProfile]'s model family when the printer model is generic/unmatched,
     * then to `MyKlipper` nozzles on Klipper/Moonraker, then `["0.4"]`.
     */
    fun nozzleSizesFor(
        model: String,
        catalog: List<String>,
        name: String = "",
        currentProfile: String? = null,
        isKlipperProtocol: Boolean = false,
    ): List<String> {
        val matched =
            strictMatches(model, catalog, name).ifEmpty {
                currentProfile
                    ?.takeIf { it in catalog }
                    ?.let { profileModelFamily(it) }
                    ?.let { family -> familyMatches(family, catalog) }
                    .orEmpty()
            }.ifEmpty {
                if (isKlipperProtocol) familyMatches("MyKlipper", catalog) else emptyList()
            }

        val sizes =
            matched
                .mapNotNull { extractNozzleSize(it) }
                .distinct()
                .sortedBy { it.toDoubleOrNull() ?: Double.MAX_VALUE }
        return sizes.ifEmpty { listOf("0.4") }
    }

    /**
     * Resolve the best bundled machine profile for a connected printer + desired [nozzle].
     *
     * Priority:
     * 1. Strict match for ([model], [name]) with [nozzle] (preferring standard single-nozzle).
     * 2. Any strict match for ([model], [name]) (preferring 0.4 nozzle).
     * 3. For generic/unmatched printers: keep [currentProfile]'s model family switched to [nozzle]
     *    if the user already picked a valid profile, else protocol-appropriate generic profile
     *    (`MyKlipper` / `MyMarlin`), else fallback.
     */
    fun findProfile(
        model: String,
        nozzle: String,
        catalog: List<String>,
        name: String = "",
        currentProfile: String? = null,
        isKlipperProtocol: Boolean = false,
        isOctoPrintProtocol: Boolean = false,
    ): String? {
        if (catalog.isEmpty()) return null

        val strict = strictMatches(model, catalog, name)
        if (strict.isNotEmpty()) {
            return pickForNozzle(strict, nozzle)
        }

        // Unmatched or generic model: preserve the user's chosen profile family across nozzle changes.
        if (currentProfile != null && currentProfile in catalog) {
            val family = profileModelFamily(currentProfile)
            if (family != null) {
                val famProfiles = familyMatches(family, catalog)
                if (famProfiles.isNotEmpty()) {
                    return pickForNozzle(famProfiles, nozzle)
                }
            }
            return currentProfile
        }

        if (isKlipperProtocol) {
            val klipper = familyMatches("MyKlipper", catalog)
            if (klipper.isNotEmpty()) return pickForNozzle(klipper, nozzle)
        }
        if (isOctoPrintProtocol) {
            val marlin = familyMatches("MyMarlin", catalog)
            if (marlin.isNotEmpty()) return pickForNozzle(marlin, nozzle)
            val klipper = familyMatches("MyKlipper", catalog)
            if (klipper.isNotEmpty()) return pickForNozzle(klipper, nozzle)
        }

        val genericKlipper = familyMatches("MyKlipper", catalog)
        if (genericKlipper.isNotEmpty()) return pickForNozzle(genericKlipper, nozzle)
        return catalog.firstOrNull { it.contains("Centauri Carbon 2", true) && extractNozzleSize(it) == "0.4" }
            ?: catalog.firstOrNull()
    }

    /**
     * Machine profiles shown in the Printer selector:
     * - When the printer has strict matches in [catalog]: those matches (plus current/dualized
     *   profiles), cleanly ordered by nozzle size.
     * - When the printer is generic/unmatched (e.g. generic Klipper, OctoPrint, unknown model):
     *   all bundled profiles in [catalog], prioritizing [currentProfile] and `MyKlipper`/`MyMarlin`
     *   at the top instead of trapping the dropdown on Centauri Carbon 2.
     */
    fun setupPrinterOptions(
        model: String,
        catalog: List<String>,
        name: String = "",
        currentProfile: String? = null,
        dualizedCurrent: String? = null,
        isKlipperProtocol: Boolean = false,
    ): List<String> {
        if (catalog.isEmpty()) return emptyList()
        val strict = strictMatches(model, catalog, name)
        if (strict.isNotEmpty()) {
            val ordered =
                (
                    strict.sortedWith(
                        compareBy<String>(
                            { extractNozzleSize(it)?.toDoubleOrNull() ?: Double.MAX_VALUE },
                            { it.contains("+") || it.contains("C nozzle", ignoreCase = true) },
                            { it },
                        ),
                    ) + listOfNotNull(currentProfile, dualizedCurrent)
                ).filter { it in catalog }.distinct()
            if (ordered.isNotEmpty()) return ordered
        }

        val prioritized =
            buildList {
                if (currentProfile != null && currentProfile in catalog) {
                    add(currentProfile)
                    profileModelFamily(currentProfile)?.let { fam ->
                        addAll(familyMatches(fam, catalog))
                    }
                }
                if (dualizedCurrent != null && dualizedCurrent in catalog) add(dualizedCurrent)
                if (isKlipperProtocol) addAll(familyMatches("MyKlipper", catalog))
                addAll(catalog.sorted())
            }
        return prioritized.distinct()
    }

    private fun familyMatches(
        family: String,
        catalog: List<String>,
    ): List<String> = catalog.filter { profileModelFamily(it).equals(family, ignoreCase = true) }

    private fun pickForNozzle(
        candidates: List<String>,
        nozzle: String,
    ): String {
        val singleNozzle = candidates.filter { !it.contains("+") && !it.contains("C nozzle", ignoreCase = true) }
        val pool = singleNozzle.ifEmpty { candidates }
        return pool.firstOrNull { extractNozzleSize(it) == nozzle }
            ?: pool.firstOrNull { extractNozzleSize(it) == "0.4" }
            ?: pool.first()
    }

    private fun matchSingleQuery(
        rawQuery: String,
        catalog: List<String>,
    ): List<String> {
        val canonical = canonicalizeAlias(rawQuery)
        val norm = normalizeText(canonical)
        if (norm.isEmpty()) return emptyList()

        // 1. Exact model-family match (prevents "Creality K1" from swallowing "K1C"/"K1 Max",
        //    "Bambu Lab A1" from swallowing "A1 mini", "Prusa MK4" from swallowing "MK4S", etc.)
        val exactFamily =
            catalog.filter { profile ->
                val fam = normalizeText(profileModelFamily(profile) ?: profile)
                fam == norm || fam.endsWith(" $norm")
            }
        if (exactFamily.isNotEmpty()) return exactFamily

        // 2. Exact family match after stripping leading "original " (e.g. "Original Prusa MK4S")
        val withoutOriginal = norm.removePrefix("original ").trim()
        if (withoutOriginal != norm && withoutOriginal.isNotEmpty()) {
            val origFamily =
                catalog.filter { profile ->
                    val fam = normalizeText(profileModelFamily(profile) ?: profile)
                    fam == withoutOriginal || fam.endsWith(" $withoutOriginal")
                }
            if (origFamily.isNotEmpty()) return origFamily
        }

        // 3. Token-level subset match on model family, preferring the shortest family name
        //    (so "Snapmaker U1" matches "Snapmaker U1", and "Centauri Carbon" prefers CC1 over CC2)
        val tokens = withoutOriginal.split(" ").filter { it.isNotBlank() }
        if (tokens.isEmpty()) return emptyList()

        val tokenMatched =
            catalog.filter { profile ->
                val famTokens = normalizeText(profileModelFamily(profile) ?: profile).split(" ").filter { it.isNotBlank() }
                tokens.all { tok -> tok in famTokens }
            }
        if (tokenMatched.isNotEmpty()) {
            val minWords =
                tokenMatched.minOf { profile ->
                    normalizeText(profileModelFamily(profile) ?: profile).split(" ").count { it.isNotBlank() }
                }
            return tokenMatched.filter { profile ->
                normalizeText(profileModelFamily(profile) ?: profile).split(" ").count { it.isNotBlank() } == minWords
            }
        }

        // 4. Substring match on normalized profile name (covers compact names like "K1Max" -> "K1 Max")
        val compact = withoutOriginal.replace(" ", "")
        if (compact.length >= 3) {
            val compactMatched =
                catalog.filter { profile ->
                    val famCompact = normalizeText(profileModelFamily(profile) ?: profile).replace(" ", "")
                    famCompact == compact || famCompact.endsWith(compact)
                }
            if (compactMatched.isNotEmpty()) return compactMatched
        }

        return emptyList()
    }

    private fun canonicalizeAlias(raw: String): String {
        val norm = normalizeText(raw)
        return when {
            norm == "cc2" || norm == "elegoo cc2" || norm == "ecc2" -> "Elegoo Centauri Carbon 2"
            norm == "cc1" || norm == "cc" || norm == "elegoo cc" || norm == "ecc" -> "Elegoo Centauri Carbon"
            norm == "c2" || norm == "ec2" -> "Elegoo Centauri 2"
            norm == "x1c" || norm == "bambu x1c" || norm == "bambu lab x1c" -> "Bambu Lab X1 Carbon"
            norm == "a1m" || norm == "a1 mini" || norm == "bambu a1 mini" -> "Bambu Lab A1 mini"
            norm == "a1" || norm == "bambu a1" -> "Bambu Lab A1"
            norm == "p1s" || norm == "bambu p1s" -> "Bambu Lab P1S"
            norm == "p1p" || norm == "bambu p1p" -> "Bambu Lab P1P"
            norm == "p2s" || norm == "bambu p2s" -> "Bambu Lab P2S"
            norm == "x1e" || norm == "bambu x1e" -> "Bambu Lab X1E"
            norm == "h2d" || norm == "bambu h2d" -> "Bambu Lab H2D"
            norm == "h2s" || norm == "bambu h2s" -> "Bambu Lab H2S"
            norm == "h2d pro" || norm == "bambu h2d pro" -> "Bambu Lab H2D Pro"
            norm == "h2c" || norm == "bambu h2c" -> "Bambu Lab H2C"
            norm == "x2d" || norm == "bambu x2d" -> "Bambu Lab X2D"
            norm == "a2l" || norm == "bambu a2l" -> "Bambu Lab A2L"
            norm == "u1" || norm == "snapmaker u1" -> "Snapmaker U1"
            norm == "ad5m" || norm == "a5m" -> "Flashforge Adventurer 5M"
            norm == "ad5m pro" || norm == "a5m pro" -> "Flashforge Adventurer 5M Pro"
            norm == "ad5x" -> "Flashforge AD5X"
            norm.contains("centauri") && norm.contains("carbon") && norm.contains("2") -> "Elegoo Centauri Carbon 2"
            norm.contains("centauri") && norm.contains("carbon") -> "Elegoo Centauri Carbon"
            norm.contains("centauri") && norm.contains("2") -> "Elegoo Centauri 2"
            else -> raw
        }
    }

    private fun normalizeText(s: String): String =
        s
            .trim()
            .lowercase()
            .replace('_', ' ')
            .replace('-', ' ')
            .replace(Regex("\\s+"), " ")
}
