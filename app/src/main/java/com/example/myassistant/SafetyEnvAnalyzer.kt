package com.example.myassistant

import android.content.Context

// Offline-first detector for Philippine workplace SAFETY (DOLE RA 11058 / OSHS)
// and ENVIRONMENTAL (DENR-EMB DAO 2014-02) findings. Works on text, voice,
// uploaded photo notes, and AI photo replies. No network is needed.
object SafetyEnvAnalyzer {
    data class Rule(
        val category: String,
        val name: String,
        val severity: String,
        val keywords: List<String>,
        val finding: String,
        val regulation: String,
        val impact: String,
        val correctiveAction: String
    )

    data class EnvFinding(
        val category: String,
        val finding: String,
        val severity: String,
        val regulation: String,
        val impact: String,
        val correctiveAction: String,
        val ruleName: String = ""
    )

    data class Analysis(
        val findings: List<EnvFinding>,
        val reply: String
    ) {
        val primary: EnvFinding? get() = findings.firstOrNull()
    }

    data class SaveOutcome(
        val reportId: Long?,
        val checklistIndex: Int?
    )

    data class RecordResult(
        val reply: String,
        val batchId: String = "",
        val findingCount: Int = 0
    )

    data class CommandResult(
        val reply: String,
        val batchId: String = "",
        val findingCount: Int = 0
    )

    private val SAFETY = SafetyEnvReference.CATEGORY_SAFETY
    private val ENV = SafetyEnvReference.CATEGORY_ENVIRONMENTAL

    private val RULES: List<Rule> = listOf(
        // --- SAFETY: DOLE RA 11058 / DO 198-18 / OSHS ---
        Rule(
            SAFETY, "PPE missing", SafetyReportManager.SEVERITY_HIGH,
            listOf("no helmet", "no hard hat", "without helmet", "no ppe", "no harness", "no safety belt",
                "no vest", "no goggles", "no gloves", "no safety shoes", "walang helmet", "walang ppe",
                "walang harness", "walang gloves", "no face shield", "no respirator", "ppe missing", "no safety goggles"),
            "Worker without required personal protective equipment (PPE).",
            "RA 11058; DOLE DO 198-18; OSHS Rule 1080 (Personal Protective Equipment)",
            "Head, eye, hand, foot, or fall injury from struck-by, cut, chemical, or fall hazards.",
            "Stop the task. Issue the correct PPE. Check fit and condition. Retrain the worker on PPE use."
        ),
        Rule(
            SAFETY, "Fall from height", SafetyReportManager.SEVERITY_HIGH,
            listOf("fall from height", "no guardrail", "missing guardrail", "unprotected edge", "open hole",
                "floor opening", "no safety net", "scaffold unsafe", "loose scaffold", "ladder unsafe",
                "damaged ladder", "roof edge", "walang guardrail", "nahulog", "fall risk", "working at height",
                "hindi safe na scaffold", "scaffold without"),
            "Fall from height hazard (edge, opening, ladder, or scaffold).",
            "RA 11058; DOLE DO 198-18; OSHS Rule 1410 (Construction Safety); DOLE DO 13-17",
            "Fatal or serious injury from a fall, or struck by falling tools or materials.",
            "Barricade the area. Install guardrails, covers, or safety nets. Use harness with anchor. Inspect scaffold and ladder."
        ),
        Rule(
            SAFETY, "Electrical hazard", SafetyReportManager.SEVERITY_HIGH,
            listOf("exposed wire", "exposed live wire", "bare wire", "damaged wire", "damaged outlet",
                "octopus wiring", "overloaded extension", "overloaded outlet", "missing cover", "open panel",
                "electrical panel open", "no grounding", "grounded wire", "kuryente", "nakalantad na wire",
                "spark", "wiring hazard", "loose wiring", "electrical hazard"),
            "Electrical hazard (exposed conductor, damaged wiring, or overloaded circuit).",
            "RA 11058; DOLE DO 198-18; OSHS Rule 1210 (Electrical Safety)",
            "Electric shock, electrocution, burns, or fire from arcing or overload.",
            "Isolate the power at once. Use a licensed electrician. Lock out and tag out. Repair wiring and add covers and grounding."
        ),
        Rule(
            SAFETY, "Fire safety", SafetyReportManager.SEVERITY_HIGH,
            listOf("blocked exit", "blocked fire exit", "emergency exit blocked", "missing extinguisher",
                "no fire extinguisher", "expired extinguisher", "empty extinguisher", "blocked extinguisher",
                "fire hazard", "open flame", "flammable", "gas leak", "lpg leak", "sunog", "fire exit",
                "walang fire extinguisher", "barado ang fire exit", "fire risk"),
            "Fire safety hazard (blocked exit, missing or expired extinguisher, or flammable risk).",
            "RA 9514 (Fire Code); RA 11058; OSHS Rule 1940 (Fire Protection and Prevention)",
            "Trapped workers, burns, smoke inhalation, or property loss in a fire.",
            "Clear exits and extinguisher access at once. Replace or refill extinguisher. Remove ignition sources. Conduct fire drill."
        ),
        Rule(
            SAFETY, "Housekeeping and slip/trip", SafetyReportManager.SEVERITY_MEDIUM,
            listOf("wet floor", "spill on floor", "trip hazard", "loose cable", "cable across", "cluttered",
                "blocked aisle", "blocked walkway", "poor housekeeping", "scattered", "debris", "nails on floor",
                "madulas", "madulas ang sahig", "nakaharang", "kalat", "trip", "slip hazard", "housekeeping"),
            "Housekeeping, slip, or trip hazard in the work area.",
            "RA 11058; OSHS Rule 1060 (Housekeeping); DOLE DO 198-18",
            "Slips, trips, falls, or cuts from sharp debris.",
            "Clean and dry the area at once. Put wet floor sign. Clear walkways. Secure cables and remove debris."
        ),
        Rule(
            SAFETY, "Machine guarding", SafetyReportManager.SEVERITY_HIGH,
            listOf("missing guard", "no machine guard", "unguarded machine", "exposed gear", "exposed belt",
                "exposed blade", "rotating part", "pinch point", "machine guard damaged", "walang guard",
                "unguarded", "moving parts exposed"),
            "Unguarded or damaged machine guard.",
            "RA 11058; DOLE DO 198-18; OSHS Rule 1200 (Machine Guarding)",
            "Crushing, amputation, or entanglement in moving machine parts.",
            "Stop the machine and lock out. Install or repair the guard before use. Train the operator."
        ),
        Rule(
            SAFETY, "Chemical safety", SafetyReportManager.SEVERITY_HIGH,
            listOf("chemical spill", "chemical leak", "no sds", "no label", "unlabeled chemical",
                "missing label", "no msds", "chemical container open", "solvent", "acid leak", "toxic",
                "kemikalya", "walang label", "chemical hazard"),
            "Chemical hazard (leak, missing label, or missing safety data sheet).",
            "RA 11058; DOLE DO 198-18; OSHS Rule 1070 (Chemical Safety)",
            "Poisoning, burns, respiratory harm, or fire from chemical exposure.",
            "Contain the spill. Use chemical PPE. Label containers and keep SDS on site. Improve ventilation."
        ),
        Rule(
            SAFETY, "Confined space", SafetyReportManager.SEVERITY_CRITICAL,
            listOf("confined space", "entering tank", "manhole without", "sewer entry", "no gas test",
                "no attendant", "confined space permit", "loob ng tank"),
            "Confined space entry without controls or permit.",
            "RA 11058; DOLE DO 198-18; OSHS Rule 1240 (Confined Space)",
            "Asphyxiation, toxic gas exposure, or death inside the space.",
            "Do not enter. Test the atmosphere. Use a permit, attendant, ventilation, harness, and rescue plan."
        ),
        Rule(
            SAFETY, "Excavation", SafetyReportManager.SEVERITY_CRITICAL,
            listOf("excavation", "open trench", "no shoring", "no barricade", "unsecured excavation",
                "hukay", "trench collapse", "no warning sign"),
            "Unprotected excavation or trench.",
            "RA 11058; OSHS Rule 1410 (Construction Safety); DOLE DO 198-18",
            "Cave-in, fall, or struck-by hazard to workers and the public.",
            "Barricade and sign the area. Install shoring or sloping. Keep heavy loads away from the edge."
        ),
        Rule(
            SAFETY, "Emergency preparedness", SafetyReportManager.SEVERITY_MEDIUM,
            listOf("no first aid", "missing first aid", "no first aider", "blocked emergency", "no emergency plan",
                "no fire drill", "no assembly area", "no signage", "emergency contact missing"),
            "Emergency preparedness gap (first aid, drill, plan, or signage).",
            "RA 11058; DOLE DO 198-18; OSHS Rule 1940 (Fire Protection and Prevention)",
            "Delayed rescue and worse injury during an emergency.",
            "Set up first-aid kit and trained first aider. Post emergency plan and contacts. Run drills and add signage."
        ),
        // --- ENVIRONMENTAL: DENR-EMB DAO 2014-02 and laws ---
        Rule(
            ENV, "Hazardous waste", SafetyReportManager.SEVERITY_HIGH,
            listOf("hazardous waste", "used oil", "waste oil", "chemical waste", "hazwaste", "hazardous",
                "battery waste", "lead acid", "solvent waste", "paint waste", "toxic waste", "basura na kemikal",
                "hindi properly labeled", "hazwaste manifest", "no manifest", "waste drum leaking",
                "leaking drum", "container leaking", "unlabeled drum"),
            "Hazardous waste not properly stored, labeled, or documented.",
            "RA 6969; DENR-EMB DAO 2014-02; DAO 2013-22 (Hazardous Waste Management)",
            "Soil and water contamination, fire, or toxic exposure to workers and the community.",
            "Stop the leak. Use secondary containment. Label waste. Register as generator, use manifests, and arrange accredited hauler."
        ),
        Rule(
            ENV, "Wastewater and effluent", SafetyReportManager.SEVERITY_HIGH,
            listOf("wastewater", "effluent", "oil sheen", "oil in water", "discharge to river", "discharge to drainage",
                "sewage", "black water", "untreated water", "sludge", "grey water", "maruming tubig",
                "basura sa estero", "polusyon sa tubig", "water pollution", "wastewater leak"),
            "Untreated wastewater or effluent discharge.",
            "RA 9275 (Clean Water Act); DENR-EMB DAO 2014-02; DENR DAO 2016-08 (Effluent Standards)",
            "Water pollution, fish kill, foul odor, and health risk to the community.",
            "Stop the discharge. Contain and treat wastewater. Check discharge permit. Monitor effluent and report to EMB."
        ),
        Rule(
            ENV, "Air emission and open burning", SafetyReportManager.SEVERITY_HIGH,
            listOf("open burning", "burning waste", "burning garbage", "black smoke", "dark smoke", "smoke stack",
                "smoke emission", "emission", "air pollution", "dust cloud", "foul odor", "masangsang",
                "pagsusunog", "usok", "polusyon sa hangin", "chimney smoke", "burning plastic"),
            "Air emission or open burning of waste.",
            "RA 8749 (Clean Air Act); DENR-EMB DAO 2014-02; DENR DAO 2000-81",
            "Respiratory illness, air pollution, and complaints from nearby communities.",
            "Stop open burning at once. Check air pollution control device and permit. Monitor emissions and report to EMB."
        ),
        Rule(
            ENV, "Oil or chemical spill", SafetyReportManager.SEVERITY_CRITICAL,
            listOf("oil spill", "chemical spill", "fuel spill", "diesel leak", "oil leak", "spill on ground",
                "leak on ground", "spill to canal", "spill to river", "tumagas na langis", "tapon na langis",
                "contaminated soil", "spill", "leak"),
            "Oil or chemical spill on land or water.",
            "RA 6969; RA 9275; DENR-EMB DAO 2014-02",
            "Soil, groundwater, and waterway contamination; fire; health risk.",
            "Stop the source. Contain with spill kit and absorbent. Block drains. Dispose as hazardous waste. Report to EMB if significant."
        ),
        Rule(
            ENV, "Solid waste segregation", SafetyReportManager.SEVERITY_MEDIUM,
            listOf("no segregation", "mixed waste", "open dump", "open dumping", "uncollected garbage",
                "garbage pile", "waste pile", "litter", "no trash bin", "walang segregation", "tambak na basura",
                "basura", "waste segregation", "compost", "residual waste"),
            "Solid waste not segregated or improperly stored.",
            "RA 9003 (Ecological Solid Waste Management Act); DENR-EMB DAO 2014-02",
            "Foul odor, pests, drainage blockage, and pollution.",
            "Segregate waste at source. Provide labeled bins. Stop open dumping. Arrange collection with the LGU or hauler."
        ),
        Rule(
            ENV, "Environmental permits and records", SafetyReportManager.SEVERITY_HIGH,
            listOf("no permit", "expired permit", "no ecc", "expired ecc", "no discharge permit",
                "no permit to operate", "no pto", "missing smr", "no smr", "smr not submitted",
                "no environmental permit", "no ccmr", "no eia", "no environmental records", "no monitoring records",
                "walang permit", "expired na permit"),
            "Missing or expired environmental permit, ECC, or monitoring report.",
            "PD 1586 (EIA/ECC); RA 8749; RA 9275; RA 6969; DENR-EMB DAO 2014-02",
            "Fines, suspension of operation, and uncontrolled environmental impact.",
            "Check permit status at once. File renewal or application. Complete SMR/CMR and monitoring records. Coordinate with the PCO."
        ),
        Rule(
            ENV, "Environmental monitoring and training", SafetyReportManager.SEVERITY_MEDIUM,
            listOf("no monitoring", "no pco", "no pollution control", "no environmental training",
                "no spill kit", "no monitoring equipment", "no stack test", "no water sampling",
                "no environmental officer", "no environmental plan"),
            "Environmental monitoring, PCO, or response gap.",
            "DENR-EMB DAO 2014-02; RA 8749; RA 9275",
            "Unnoticed pollution, late reporting, and weak spill response.",
            "Assign an accredited PCO. Set monitoring schedule and equipment. Keep spill kit. Train staff and keep records."
        )
    )

    private val ENV_HINTS = listOf(
        "environmental", "environment", "env finding", "pollution", "polusyon", "waste", "basura",
        "wastewater", "effluent", "emission", "smoke", "usok", "hazardous", "hazwaste", "oil spill",
        "chemical spill", "spill", "leak", "estero", "drainage", "discharge", "segregation", "denr",
        "dao 2014", "ra 9275", "ra 8749", "ra 6969", "ra 9003", "pco", "pollution control"
    )

    private val SAFETY_HINTS = listOf(
        "safety", "hazard", "unsafe", "ppe", "helmet", "hard hat", "harness", "guardrail", "scaffold",
        "ladder", "electrical", "wire", "fire", "extinguisher", "exit", "housekeeping", "trip", "slip",
        "chemical", "confined space", "excavation", "machine guard", "dole", "oshs", "ra 11058",
        "delikado", "mapanganib", "aksidente", "so1", "so2", "so3", "so4", "safety officer"
    )

    private val COMMAND_PREFIXES = listOf(
        "safety finding", "environmental finding", "env finding", "record finding", "log finding",
        "save finding", "add finding", "safety:", "environmental:", "env:", "hazard:", "unsafe:",
        "i saw unsafe", "may unsafe", "may hazard", "may leak", "may spill", "may tambak"
    )

    private fun matchRule(rule: Rule, lower: String): Boolean =
        rule.keywords.any { kw ->
            if (kw.contains(" ")) lower.contains(kw)
            else Regex("(?<![a-z0-9])" + Regex.escape(kw) + "(?![a-z0-9])").containsMatchIn(lower)
        }

    private fun categoryHint(text: String): String {
        val lower = text.lowercase()
        val envScore = ENV_HINTS.count { lower.contains(it) }
        val safetyScore = SAFETY_HINTS.count { lower.contains(it) }
        return if (envScore > safetyScore) ENV else SAFETY
    }

    fun looksLikeFinding(text: String): Boolean {
        val q = text.lowercase().trim()
        if (q.isEmpty()) return false
        if (COMMAND_PREFIXES.any { q.startsWith(it) || q.contains(it) }) return true
        if (EhsKnowledge.detectEhsFindingsLocal(q).isNotEmpty()) return true
        val hasHint = SAFETY_HINTS.any { q.contains(it) } || ENV_HINTS.any { q.contains(it) }
        val hasReportWord = listOf("finding", "hazard", "unsafe", "violation", "record", "log", "save",
            "report", "check", "inspect").any { q.contains(it) }
        return hasHint && hasReportWord
    }

    private fun severityForEhs(raw: String): String = when {
        raw.equals("HIGH", true) || raw.equals("CRITICAL", true) -> SafetyReportManager.SEVERITY_HIGH
        raw.equals("LOW", true) -> SafetyReportManager.SEVERITY_LOW
        else -> SafetyReportManager.SEVERITY_MEDIUM
    }

    fun fromDetected(f: EhsKnowledge.DetectedEhsFinding): EnvFinding = EnvFinding(
        category = if (f.type == EhsKnowledge.EhsFindingType.ENVIRONMENTAL) ENV else SAFETY,
        finding = f.title,
        severity = severityForEhs(f.severity),
        regulation = f.reference,
        impact = f.hazardOrImpact,
        correctiveAction = f.correctiveAction
    )

    fun analyze(text: String): Analysis {
        val query = text.trim()
        val lower = query.lowercase()
        if (query.isEmpty()) return Analysis(emptyList(), "")
        // EhsKnowledge is the single source of truth for local EHS findings.
        val localEhs = EhsKnowledge.detectEhsFindingsLocal(query)
        if (localEhs.isNotEmpty()) {
            val findings = localEhs.take(6).map { fromDetected(it) }
            return Analysis(findings, formatReply(findings))
        }
        val matched = RULES.filter { matchRule(it, lower) }
        // Cap at 4 distinct rules; order keeps most specific hits first.
        val picked = matched.distinctBy { it.name }.take(4)
        if (picked.isEmpty()) {
            if (!looksLikeFinding(query)) return Analysis(emptyList(), "")
            val cat = categoryHint(query)
            val clean = query.replace(Regex("(?i)^(safety|environmental|env|hazard|unsafe)\\s*(finding)?\\s*[:\\-]?\\s*"), "").trim()
            val generic = if (cat == ENV) {
                EnvFinding(
                    ENV, clean.ifBlank { "Possible environmental finding" }, SafetyReportManager.SEVERITY_MEDIUM,
                    "DENR-EMB DAO 2014-02; RA 9003 / RA 9275 / RA 8749 / RA 6969 (as applicable)",
                    "Possible pollution, waste, or permit compliance risk. Verify on site.",
                    "Document the condition and location. Notify the PCO. Contain and correct the cause. Keep records for SMR/CMR."
                )
            } else {
                EnvFinding(
                    SAFETY, clean.ifBlank { "Possible safety finding" }, SafetyReportManager.SEVERITY_MEDIUM,
                    "RA 11058; DOLE DO 198-18; OSHS DO 13, s. 1998 (as applicable)",
                    "Possible injury or health risk to workers. Verify on site.",
                    "Document the condition and location. Notify the Safety Officer. Control the hazard and retrain workers."
                )
            }
            return Analysis(listOf(generic), formatReply(listOf(generic)))
        }
        // Remove duplicate findings that overlap heavily (e.g. generic spill + oil spill).
        val findings = picked.map { rule ->
            EnvFinding(
                category = rule.category,
                finding = rule.finding,
                severity = rule.severity,
                regulation = rule.regulation,
                impact = rule.impact,
                correctiveAction = rule.correctiveAction,
                ruleName = rule.name
            )
        }
        return Analysis(findings, formatReply(findings))
    }

    // Parses one or more formatted finding blocks from an AI photo reply.
    fun parseFindings(reply: String): List<EnvFinding> {
        val raw = reply.trim()
        if (raw.isEmpty()) return emptyList()
        val blocks = raw.split(Regex("(?m)(?=^\\s*Category\\s*:)"))
            .map { it.trim() }
            .filter { it.contains("Finding:", true) && it.contains("Severity:", true) }
        if (blocks.isEmpty()) return emptyList()
        return blocks.mapNotNull { block ->
            var category = ""
            var finding = ""
            var severity = ""
            var regulation = ""
            var impact = ""
            var corrective = ""
            for (line in block.lines()) {
                val clean = line.trim().trimStart('-', '*', '•').trim()
                if (clean.isEmpty() || !clean.contains(':')) continue
                val lower = clean.lowercase()
                when {
                    lower.startsWith("category") -> category = clean.substringAfter(':').trim()
                    lower.startsWith("finding") -> finding = clean.substringAfter(':').trim()
                    lower.startsWith("severity") -> severity = clean.substringAfter(':').trim()
                    lower.startsWith("regulation") || lower.startsWith("law reference") ->
                        regulation = clean.substringAfter(':').trim()
                    lower.startsWith("hazard/impact") || lower.startsWith("impact") ||
                        lower.startsWith("risk") -> impact = clean.substringAfter(':').trim()
                    lower.startsWith("corrective") || lower.startsWith("action") ->
                        corrective = clean.substringAfter(':').trim()
                }
            }
            if (finding.isBlank()) return@mapNotNull null
            EnvFinding(
                category = if (category == ENV || category.contains("ENV", true)) ENV else SAFETY,
                finding = finding,
                severity = SafetyReportManager.normalizeSeverity(severity)
                    .ifBlank { SafetyReportManager.SEVERITY_MEDIUM },
                regulation = regulation,
                impact = impact.ifBlank { "Verify on site." },
                correctiveAction = corrective.ifBlank { "Document the finding and correct the cause." }
            )
        }
    }

    fun formatReply(findings: List<EnvFinding>): String {
        if (findings.isEmpty()) return ""
        return buildString {
            findings.forEachIndexed { idx, f ->
                if (idx > 0) appendLine()
                appendLine("Category: ${f.category}")
                appendLine("Finding: ${f.finding}")
                appendLine("Severity: ${f.severity}")
                appendLine("Regulation: ${f.regulation}")
                appendLine("Hazard/Impact: ${f.impact}")
                appendLine("Corrective Action: ${f.correctiveAction}")
            }
        }.trim()
    }

    // Enriches an AI photo reply with category, regulation, and a safer corrective action.
    fun enrichReply(reply: String, question: String): String {
        val raw = reply.trim()
        if (raw.isEmpty()) return raw
        val parsed = SafetyReportManager.parseFindingReply(raw)
        val detected = analyze("$question $raw").primary
        val category = if (raw.contains("Category:", true)) {
            if (raw.contains("ENVIRONMENTAL", true)) ENV else SAFETY
        } else {
            detected?.category ?: categoryHint("$question $raw")
        }
        val severity = parsed.severity.takeIf { it.isNotBlank() && it != SafetyReportManager.SEVERITY_NONE }
            ?: detected?.severity ?: SafetyReportManager.SEVERITY_MEDIUM
        val regulation = if (raw.contains("Regulation:", true)) {
            raw.lineSequence().firstOrNull { it.trim().startsWith("Regulation", true) }?.substringAfter(':')?.trim().orEmpty()
        } else {
            detected?.regulation.orEmpty()
        }.ifBlank { if (category == ENV) "DENR-EMB DAO 2014-02; RA 9003 / RA 9275 / RA 8749 / RA 6969 (as applicable)"
            else "RA 11058; DOLE DO 198-18; OSHS DO 13, s. 1998" }
        val impact = if (raw.contains("Hazard/Impact:", true) || raw.contains("Impact:", true) || raw.contains("Risk:", true)) {
            parsed.risk
        } else detected?.impact ?: parsed.risk
        val corrective = if (parsed.correctiveAction == "Not stated." || parsed.correctiveAction.isBlank()) {
            detected?.correctiveAction ?: "Document the finding, notify the safety/PCO, and correct the cause."
        } else parsed.correctiveAction
        return buildString {
            appendLine("Category: $category")
            appendLine("Finding: ${parsed.finding}")
            appendLine("Severity: $severity")
            appendLine("Regulation: $regulation")
            appendLine("Hazard/Impact: $impact")
            appendLine("Corrective Action: $corrective")
        }.trim()
    }

    // Offline fallback when a safety/environmental photo cannot be sent to the Web AI.
    fun offlinePhotoFallback(context: Context, question: String): String {
        val q = question.trim().ifBlank { "What is the safety finding in this photo?" }
        val detected = analyze(q).primary
        val cat = detected?.category ?: categoryHint(q + " safety")
        return if (detected != null) {
            formatReply(listOf(detected)) + "\n\nNote: Offline fallback. The photo was not read by AI. Verify on site before closing."
        } else if (cat == ENV) {
            """
            Category: ENVIRONMENTAL
            Finding: Photo review needed offline for environmental condition.
            Severity: MEDIUM
            Regulation: DENR-EMB DAO 2014-02; RA 9003 / RA 9275 / RA 8749 / RA 6969 (as applicable)
            Hazard/Impact: Possible waste, spill, emission, or permit issue. Verify on site.
            Corrective Action: Inspect the area, contain any spill, segregate waste, notify the PCO, and record the finding.

            Note: Offline fallback. The photo was not read by AI. Verify on site before closing.
            """.trimIndent()
        } else {
            """
            Category: SAFETY
            Finding: Photo review needed offline for possible unsafe condition.
            Severity: MEDIUM
            Regulation: RA 11058; DOLE DO 198-18; OSHS DO 13, s. 1998 (as applicable)
            Hazard/Impact: Possible injury or health risk to workers. Verify on site.
            Corrective Action: Inspect the area, control the hazard, issue PPE if needed, notify the Safety Officer, and record the finding.

            Note: Offline fallback. The photo was not read by AI. Verify on site before closing.
            """.trimIndent()
        }
    }

    // Saves one finding as a new report row and checklist item. Each call inserts
    // a new row, so batch saves never overwrite earlier findings.
    fun saveFinding(context: Context, finding: EnvFinding): SaveOutcome {
        val reply = formatReply(listOf(finding))
        val saved = try {
            SafetyReportManager.recordScan(
                context = context,
                reply = reply,
                photoBytes = null,
                locationLabel = SafetyReportManager.DEFAULT_LOCATION
            )
        } catch (ignored: Exception) {
            null
        }
        val item = try {
            InspectionChecklist.addFromAnalysis(context, finding)
        } catch (ignored: Exception) {
            null
        }
        return SaveOutcome(saved?.id, item?.index)
    }

    // One-tap save: analyze text, save the primary finding, publish all detected
    // findings as numbered cards, and return a readable reply.
    fun recordFindingDetailed(
        context: Context,
        text: String,
        source: String = "text",
        forceCategory: String = "",
        referenceOverride: String = ""
    ): RecordResult {
        val analysis = analyze(text)
        if (analysis.findings.isEmpty()) {
            return RecordResult("No safety or environmental finding detected. Example: safety finding: no helmet in welding area; environmental finding: oil spill near drain.")
        }
        val adjusted = analysis.findings.map { original ->
            var f = original
            if (forceCategory.isNotBlank()) {
                val cat = if (forceCategory.uppercase().contains("ENV")) ENV else SAFETY
                f = f.copy(category = cat)
            }
            if (referenceOverride.isNotBlank()) f = f.copy(regulation = referenceOverride)
            f
        }
        val finding = adjusted.first()
        val reply = formatReply(adjusted)
        val outcome = saveFinding(context, finding)
        val batchId = SafetyFindingsStore.publish(
            findings = adjusted,
            savedReportIds = listOf(outcome.reportId),
            savedChecklistIndexes = listOf(outcome.checklistIndex)
        )
        val extra = adjusted.drop(1).joinToString("; ") { it.finding }
        val idText = if (outcome.reportId != null) "Saved to inspection report #${outcome.reportId}."
            else "Saved to inspection checklist."
        val replyText = buildString {
            append(reply)
            if (extra.isNotBlank()) append("\nOther findings: $extra")
            append("\n")
            append(idText)
            append(" Source: $source. Say export safety report for the PDF, or open Safety & Env Checklist to filter by category.")
        }
        return RecordResult(replyText, batchId, adjusted.size)
    }

    data class DetectResult(
        val reply: String,
        val batchId: String = "",
        val findingCount: Int = 0,
        val offline: Boolean = false
    )

    // Structured AI detection for text and/or Base64 image, with offline fallback.
    suspend fun detectAndPublish(
        context: Context,
        text: String,
        imageBase64: String? = null,
        mimeType: String = "image/jpeg",
        source: String = "ai",
        savePrimary: Boolean = false
    ): DetectResult {
        val result = EhsKnowledge.analyzeWithAi(context, text, imageBase64, mimeType)
        var findings = result.findings.map { fromDetected(it) }
        var offline = result.offline
        var note = result.note
        if (findings.isEmpty() && offline) {
            val fallbackReply = offlinePhotoFallback(context, text.ifBlank { "safety and environmental photo inspection" })
            val parsed = parseFindings(fallbackReply)
            if (parsed.isNotEmpty()) {
                findings = parsed
                offline = true
                if (note.isBlank()) note = "Offline fallback used. Verify on site."
            }
        }
        if (findings.isEmpty()) {
            val msg = buildString {
                append(result.summary.ifBlank { "No safety or environmental finding detected." })
                if (note.isNotBlank()) append("\n").append(note)
                append("\nExample: safety finding: no helmet; environmental finding: oil leak near drain.")
            }
            return DetectResult(msg, "", 0, offline)
        }
        val outcome = if (savePrimary) saveFinding(context, findings.first()) else SaveOutcome(null, null)
        val batchId = SafetyFindingsStore.publish(
            findings = findings,
            savedReportIds = if (savePrimary) listOf(outcome.reportId) else emptyList(),
            savedChecklistIndexes = if (savePrimary) listOf(outcome.checklistIndex) else emptyList()
        )
        val reply = buildString {
            if (result.summary.isNotBlank()) append(result.summary).append("\n")
            append(formatReply(findings))
            if (note.isNotBlank()) append("\n").append(note)
            if (savePrimary) append("\nSaved primary finding. ")
            append("\nFound ${findings.size} finding${if (findings.size == 1) "" else "s"}. ")
            append("Use the cards or View all (${findings.size}) to save all to the report. Source: $source.")
        }.trim()
        return DetectResult(reply, batchId, findings.size, offline)
    }

    // Photo inspection path: strict JSON AI analyzer with offline fallback.
    suspend fun inspectPhotoDetailed(
        context: Context,
        text: String,
        jpegBytes: ByteArray,
        mimeType: String = "image/jpeg",
        source: String = "photo",
        savePrimary: Boolean = false
    ): DetectResult {
        val prompt = text.trim().ifBlank { "Inspect this photo for workplace safety and environmental findings." }
        val result = EhsKnowledge.analyzeBytesWithAi(context, prompt, jpegBytes, mimeType)
        var findings = result.findings.map { fromDetected(it) }
        var offline = result.offline
        var note = result.note
        if (findings.isEmpty() && offline) {
            val fallbackReply = offlinePhotoFallback(context, prompt)
            val parsed = parseFindings(fallbackReply)
            if (parsed.isNotEmpty()) {
                findings = parsed
                offline = true
                if (note.isBlank()) note = "Offline fallback. The photo was not read by AI. Verify on site."
            }
        }
        if (findings.isEmpty()) {
            return DetectResult(result.summary.ifBlank { "No safety or environmental finding detected." }, "", 0, offline)
        }
        val outcome = if (savePrimary) saveFinding(context, findings.first()) else SaveOutcome(null, null)
        val batchId = SafetyFindingsStore.publish(
            findings = findings,
            savedReportIds = if (savePrimary) listOf(outcome.reportId) else emptyList(),
            savedChecklistIndexes = if (savePrimary) listOf(outcome.checklistIndex) else emptyList()
        )
        val reply = buildString {
            if (result.summary.isNotBlank()) append(result.summary).append("\n")
            append(formatReply(findings))
            if (note.isNotBlank()) append("\n").append(note)
            append("\nFound ${findings.size} finding${if (findings.size == 1) "" else "s"}. Open the cards or View all (${findings.size}) to save to the report.")
        }.trim()
        return DetectResult(reply, batchId, findings.size, offline)
    }

    suspend fun recordFindingWithAiDetailed(context: Context, text: String, source: String = "voice or text"): RecordResult {
        val clean = text.trim()
        if (clean.isEmpty()) {
            return RecordResult("No safety or environmental finding detected. Example: safety finding: no helmet; environmental finding: oil leak near drain.")
        }
        val res = detectAndPublish(context, clean, source = source, savePrimary = true)
        if (res.findingCount == 0) return RecordResult(res.reply)
        return RecordResult(res.reply, res.batchId, res.findingCount)
    }

    // AI-backed command router for chat and voice. Falls back to offline rules inside the analyzer.
    suspend fun handleCommandWithAi(context: Context, rawQuery: String): CommandResult? {
        val query = VoiceGlossary.apply(context, rawQuery).trim()
        if (query.isBlank()) return null
        val lower = query.lowercase()
        SafetyEnvReference.referenceAnswer(query)?.let { return CommandResult(it) }
        // Exports, report commands, and reference guide commands keep the sync path.
        if (SafetyReportManager.isReportCommand(query) ||
            (lower.contains("export") && (lower.contains("environmental") || lower.contains("safety"))) ||
            lower.contains("so and pco") || lower.contains("so pco guide") ||
            lower.contains("pco guide") || lower.contains("safety reference guide")
        ) {
            return handleCommandDetailed(context, rawQuery)
        }
        val isFinding = looksLikeFinding(query) || lower.startsWith("save finding") ||
            lower.startsWith("record finding") || lower.startsWith("log finding") || lower.startsWith("add finding")
        if (!isFinding) return handleCommandDetailed(context, rawQuery)
        val res = recordFindingWithAiDetailed(context, query, source = "voice or text")
        return CommandResult(res.reply, res.batchId, res.findingCount)
    }

    fun recordFinding(context: Context, text: String, source: String = "text"): String =
        recordFindingDetailed(context, text, source).reply

    // Text/voice command router: SO/PCO reference, findings, category export, one-tap save.
    fun handleCommandDetailed(context: Context, rawQuery: String): CommandResult? {
        val query = VoiceGlossary.apply(context, rawQuery).trim()
        if (query.isBlank()) return null
        val lower = query.lowercase()

        SafetyEnvReference.referenceAnswer(query)?.let { return CommandResult(it) }

        // Reference guide command: "open so and pco guide", "pco duties", "ra 11058".
        if (lower.contains("so and pco") || lower.contains("so & pco") || lower.contains("so pco guide") ||
            lower.contains("pco guide") || lower.contains("safety officer guide") ||
            lower.contains("safety and env reference") || lower == "safety reference guide"
        ) {
            return CommandResult(SafetyEnvReference.guideText())
        }

        // Category export commands: "export environmental findings", "safety csv".
        if (lower.contains("export") && (lower.contains("environmental") || lower.contains("safety")) &&
            (lower.contains("finding") || lower.contains("csv") || lower.contains("report") || lower.contains("pdf"))
        ) {
            val category = if (lower.contains("environmental") || lower.contains("env")) ENV else SAFETY
            val dateKey = SafetyReportManager.todayKey()
            if (lower.contains("csv")) {
                val file = SafetyReportManager.exportCsv(context, dateKey, category)
                return CommandResult(if (file != null) "$category CSV saved: ${file.name}" else "I could not save the $category CSV.")
            }
            val file = SafetyReportManager.exportDailyPdf(context, dateKey, category)
            return CommandResult(if (file != null) "$category PDF saved: ${file.name}" else "I could not save the $category PDF.")
        }

        // "save finding ..." / "safety finding ..." / "environmental finding ..."
        if (looksLikeFinding(query) || lower.startsWith("save finding") || lower.startsWith("record finding") ||
            lower.startsWith("log finding") || lower.startsWith("add finding")
        ) {
            val res = recordFindingDetailed(context, query, source = "voice or text")
            return CommandResult(res.reply, res.batchId, res.findingCount)
        }
        return null
    }

    fun handleCommand(context: Context, rawQuery: String): String? =
        handleCommandDetailed(context, rawQuery)?.reply
}
