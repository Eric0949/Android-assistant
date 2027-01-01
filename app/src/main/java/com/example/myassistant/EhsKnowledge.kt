package com.example.myassistant

import android.content.Context
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

// Single source of truth for Philippine Safety Officer (DOLE RA 11058 / OSHS)
// and Pollution Control Officer (DENR-EMB DAO 2014-02) reference knowledge,
// local finding rules, AI structured analysis, and prompt injection.
// Field guide only: verify final compliance against the facility ECC/PTO/DP
// and the latest DOLE/DENR issuances.
object EhsKnowledge {
    const val CATEGORY_SAFETY = "SAFETY"
    const val CATEGORY_ENVIRONMENTAL = "ENVIRONMENTAL"
    const val SEVERITY_HIGH = "HIGH"
    const val SEVERITY_MEDIUM = "MEDIUM"
    const val SEVERITY_LOW = "LOW"

    enum class EhsFindingType { SAFETY, ENVIRONMENTAL }

    data class DetectedEhsFinding(
        val type: EhsFindingType,
        val title: String,
        val severity: String,
        val reference: String,
        val hazardOrImpact: String,
        val correctiveAction: String
    )

    data class EhsAnalysisResult(
        val summary: String,
        val findings: List<DetectedEhsFinding>,
        val offline: Boolean = false,
        val note: String = ""
    )

    data class EhsRoleGuide(
        val id: String,
        val title: String,
        val subtitle: String,
        val mandate: String,
        val coreJobDescription: List<String>,
        val levelsOrCategories: List<String>,
        val mandatoryReports: List<String>,
        val coreLaws: List<String>,
        val verificationNote: String
    )

    data class SoLevel(
        val id: String,
        val title: String,
        val qualification: String,
        val scope: String
    )

    data class EhsLaw(
        val code: String,
        val title: String,
        val scope: String,
        val keyPoints: List<String>
    )

    val SO_LEVELS: List<SoLevel> = listOf(
        SoLevel(
            "SO1",
            "Safety Officer 1 (SO1)",
            "Entry level. Basic OSH orientation or DOLE-recognized basic safety course (commonly 1-day BOSH).",
            "Low-risk establishment or small workforce."
        ),
        SoLevel(
            "SO2",
            "Safety Officer 2 (SO2)",
            "40-hour Basic Occupational Safety and Health (BOSH) or Construction Safety and Health (COSH) training recognized by DOLE.",
            "Low to medium risk establishment or small to medium workforce."
        ),
        SoLevel(
            "SO3",
            "Safety Officer 3 (SO3)",
            "40-hour BOSH/COSH plus 48-hour advanced OSH training and at least 2 years relevant OSH experience.",
            "Medium to high risk establishment, larger workforce, or high-hazard operations."
        ),
        SoLevel(
            "SO4",
            "Safety Officer 4 (SO4)",
            "40-hour BOSH/COSH plus 80-hour advanced OSH training and at least 4 years relevant OSH experience.",
            "Highest level. High-risk or large establishment, OSH head, manager, or consultant."
        )
    )

    val PCO_CATEGORIES: List<String> = listOf(
        "Category A: small or low-pollution establishment. Requires a DENR-EMB accredited 40-hour PCO training. PCO accreditation is renewable every 3 years.",
        "Category B: large, high-pollution, or hazardous-waste generating establishment. Requires 40-hour PCO training plus the required technical qualifications and relevant experience. PCO accreditation is renewable every 3 years."
    )

    val EHS_ROLE_GUIDES: List<EhsRoleGuide> = listOf(
        EhsRoleGuide(
            id = "SO",
            title = "Safety Officer (SO1-SO4)",
            subtitle = "OSH — DOLE RA 11058 / DO 198-18 and OSHS (DO 13, s. 1998)",
            mandate = "The Safety Officer helps the employer build and run a safe workplace under RA 11058 and its IRR, DOLE DO 198-18. The SO implements the OSH Program, advises on legal compliance, controls hazards before work starts, and has the authority to recommend stopping work when there is imminent danger.",
            coreJobDescription = listOf(
                "Do daily and weekly safety inspections of work areas, tools, equipment, and activities.",
                "Prepare and update HIRAC (Hazard Identification, Risk Assessment, and Control) and safe work procedures.",
                "Control Permit-to-Work (PTW) for Hot Work, Work at Heights, Confined Space, Electrical/LOTO, Excavation, and Lifting.",
                "Inspect PPE use, machine guarding, fire protection and egress, scaffolding, ladders, and emergency equipment.",
                "Lead or join toolbox meetings, safety orientations, and skills training.",
                "Act as HSC (Health and Safety Committee) secretary: keep minutes, agenda, action items, and quarterly reports.",
                "Investigate near misses, accidents, and dangerous occurrences; track corrective and preventive actions (CAPA) until closed.",
                "Maintain OSH records and submit DOLE reports on time.",
                "Recommend stop-work when an imminent danger cannot be controlled at once."
            ),
            levelsOrCategories = SO_LEVELS.map { level -> "${level.title}: ${level.qualification} Scope: ${level.scope}" },
            mandatoryReports = listOf(
                "WAIR (Work Accident/Incident Report): submit to DOLE by the 30th day of the following month for accidents and dangerous occurrences. For fatal or permanent-disability accidents, report within 24 hours under DO 198-18.",
                "AEDR (Annual Work Accident/Illness Exposure Data Report): submit by January 30 of the following year.",
                "AMR (Annual Medical Report): submit by March 31 of the following year.",
                "HSC Minutes and Quarterly Reports: keep minutes and submit the Safety and Health Committee quarterly report.",
                "DOLE Rule 1020 registration and CSHP (Construction Safety and Health Program): register the establishment and submit the CSHP for construction projects as required."
            ),
            coreLaws = listOf(
                "RA 11058 — Occupational Safety and Health (OSH) Law",
                "DOLE DO 198-18 — IRR of RA 11058",
                "OSHS DO 13, s. 1998 — Rules 1030/1040 (OSH Program, HSC), 1070/1080 (Chemical, PPE), 1100/1200 (Hot Work, Machine Guarding), 1210/1410 (Electrical, Construction), 1940 (Fire Protection)",
                "RA 9514 — Fire Code of the Philippines",
                "DOLE DO 13-17 — Construction Safety Guidelines"
            ),
            verificationNote = "Check DOLE issuances, the OSH Program, and the establishment risk classification for the exact SO level, training hours, and report schedule that apply."
        ),
        EhsRoleGuide(
            id = "PCO",
            title = "Pollution Control Officer (PCO)",
            subtitle = "DENR-EMB DAO 2014-02 and environmental laws",
            mandate = "The accredited PCO monitors and ensures the establishment's compliance with DENR-EMB environmental laws, permits, and standards. The PCO runs the environmental management program, tracks permits and reports, controls pollution facilities and hazardous waste, and coordinates with DENR-EMB and service providers.",
            coreJobDescription = listOf(
                "Track and renew permits and registrations: ECC/CNC, Permit to Operate (PTO) for Air, Discharge Permit for Water, and Hazardous Waste Generator ID (HWID).",
                "Inspect Materials Recovery Facility (MRF) and solid waste segregation practices.",
                "Check hazardous waste storage: impervious floor, 110% secondary containment, GHS-compliant labels, SDS binder, and spill kits.",
                "Monitor STP/WWTP, oil-water separator, grease trap, and effluent quality.",
                "Check APSF, boiler, genset, and stack emission compliance and monitoring.",
                "Coordinate with licensed TSD (Treatment, Storage, and Disposal) transporters, hazardous waste manifests, and Certificates of Treatment (COT).",
                "Conduct environmental training, spill response drills, and emergency preparedness activities.",
                "Maintain environmental monitoring records and prepare SMR, CMR, and incident reports.",
                "Liaise with DENR-EMB and support ECC conditions, audits, and inspections."
            ),
            levelsOrCategories = PCO_CATEGORIES,
            mandatoryReports = listOf(
                "SMR (Self-Monitoring Report): quarterly submission within 15 days after the end of each quarter, with the required monitoring results.",
                "CMR (Compliance Monitoring Report): semi-annual submission for projects with an ECC or as required by the ECC/permit.",
                "HW Manifest and COT: per haul-out of hazardous waste, using the DENR-EMB manifest system and accredited TSD.",
                "Third-party stack emission and effluent laboratory test reports: on the frequency required by the permit and DAO 2014-02.",
                "Renewals for ECC/PTO/Discharge Permit and other registrations before expiry."
            ),
            coreLaws = listOf(
                "DENR-EMB DAO 2014-02 — Revised Guidelines in the Accreditation of Pollution Control Officers",
                "PD 1586 — Environmental Impact Statement System (EIA/ECC)",
                "RA 8749 — Philippine Clean Air Act of 1999",
                "RA 9275 — Philippine Clean Water Act of 2004",
                "RA 9003 — Ecological Solid Waste Management Act of 2000",
                "RA 6969 — Toxic Substances and Hazardous and Nuclear Wastes Control Act"
            ),
            verificationNote = "Check the facility ECC, PTO, Discharge Permit, HWID, and current DENR-EMB memoranda for exact PCO category, reporting forms, and deadlines."
        )
    )

    val EHS_LAWS: List<EhsLaw> = listOf(
        EhsLaw("RA 11058", "Occupational Safety and Health (OSH) Law", "Workplace OSH in all establishments.", listOf("OSH Program and safety organization; Safety Officer and HSC by risk and size; hazard control, PPE, training, reporting, penalties.")),
        EhsLaw("DOLE DO 198-18", "Implementing Rules and Regulations of RA 11058", "OSH Program, SO1-SO4, HSC, OSH reports.", listOf("Safety Officer levels and training; OSH Program; Work Accident/Incident Report; HSC; annual reports.")),
        EhsLaw("DOLE DO 13, s. 1998 (OSHS)", "Occupational Safety and Health Standards", "General workplace safety rules.", listOf("Rule 1030/1040 OSH Program and HSC; 1060 Housekeeping; 1070 Chemical; 1080 PPE; 1100 Hot Work; 1200 Machine Guarding; 1210 Electrical; 1220 Lifting; 1410 Construction; 1940 Fire Protection.")),
        EhsLaw("RA 9514", "Fire Code of the Philippines", "Fire safety and prevention.", listOf("Clear exits; fire extinguishers; hot work controls; fire safety permits and drills.")),
        EhsLaw("DENR-EMB DAO 2014-02", "PCO Accreditation Guidelines", "PCO categories, training, duties, and reports.", listOf("Accredited PCO; Category A/B; SMR, CMR, permits, hazardous waste, monitoring.")),
        EhsLaw("PD 1586", "Environmental Impact Statement System", "EIA and ECC requirement.", listOf("Secure ECC before operation; comply with ECC conditions and CMR.")),
        EhsLaw("RA 8749", "Philippine Clean Air Act of 1999", "Air emissions and air quality.", listOf("No open burning; meet emission standards; PTO for air sources; stack testing and monitoring.")),
        EhsLaw("RA 9275", "Philippine Clean Water Act of 2004", "Wastewater, effluent, and water quality.", listOf("Discharge permit; meet effluent standards; monitor STP/WWTP and effluent.")),
        EhsLaw("RA 9003", "Ecological Solid Waste Management Act", "Solid waste management.", listOf("Segregate at source; no open dumping; MRF and collection; proper disposal.")),
        EhsLaw("RA 6969", "Toxic Substances and Hazardous and Nuclear Wastes Control Act", "Hazardous waste and toxic chemicals.", listOf("HWID registration; manifests and COT; proper storage, labels, SDS, containment, licensed TSD."))
    )

    // Injected into chat, voice, and live AI system prompts.
    val EHS_SYSTEM_PROMPT_SUMMARY: String = buildString {
        append("You act as a certified Philippine Safety Officer (SO4, DOLE RA 11058 / DO 198-18 and OSHS) and Pollution Control Officer (DENR-EMB DAO 2014-02) when asked about job descriptions, reports, compliance, or inspections. ")
        append("SO duties: daily/weekly inspections, HIRAC, Permit-to-Work (Hot Work, Heights, Confined Space, Electrical/LOTO, Excavation, Lifting), PPE/machine guarding/fire/egress/scaffolding checks, toolbox meetings, drills, HSC secretary, near-miss/accident investigation and CAPA, DOLE reports, and stop-work recommendation for imminent danger. ")
        append("SO levels: SO1 entry; SO2 40-hr BOSH/COSH; SO3 plus 48-hr advanced training and 2 years experience; SO4 plus 80-hr advanced training and 4 years experience. ")
        append("SO reports: WAIR by the 30th of the following month, AEDR by Jan 30, AMR by Mar 31, HSC minutes/quarterly reports, DOLE Rule 1020 and CSHP. ")
        append("PCO duties: permit tracking/renewal (ECC/CNC, PTO Air, Discharge Permit Water, HWID), MRF and waste segregation checks, hazardous waste storage (impervious floor, 110% secondary containment, GHS labels, SDS binder, spill kits), STP/WWTP/oil-water separator/grease trap and effluent monitoring, APSF/boiler/genset/stack compliance, licensed TSD/manifest/COT coordination, training and spill drills. ")
        append("PCO categories: Category A small/low-pollution and Category B large/high-pollution/hazwaste, both 40-hr PCO training and accreditation renewable every 3 years. ")
        append("PCO reports: SMR quarterly within 15 days after quarter end, CMR semi-annual for ECC, HW Manifest and COT per haul-out, third-party stack/effluent lab reports, ECC/PTO/DP renewals. ")
        append("Core laws: RA 11058/DO 198-18, OSHS Rules 1030/1040, 1070/1080, 1100/1200, 1210/1410, 1940, RA 9514, DAO 2014-02, PD 1586, RA 8749, RA 9275, RA 9003, RA 6969. ")
        append("Always classify workplace observations or photos as SAFETY, ENVIRONMENTAL, or BOTH. Cite risk severity (HIGH/MEDIUM/LOW), exact Philippine law or OSHS rule reference, hazard/impact, and a clear corrective action. ")
        append("Remind the user to verify final compliance against the facility-specific ECC/PTO/DP and the latest DOLE and DENR-EMB issuances.")
    }

    fun roleGuide(id: String): EhsRoleGuide? {
        val key = id.trim().uppercase(Locale.US)
        return EHS_ROLE_GUIDES.firstOrNull { it.id == key } ?: when {
            key.startsWith("SO") || key.contains("SAFETY") || key.contains("OSH") -> EHS_ROLE_GUIDES.firstOrNull { it.id == "SO" }
            key.startsWith("PCO") || key.contains("POLLUTION") || key.contains("ENV") -> EHS_ROLE_GUIDES.firstOrNull { it.id == "PCO" }
            else -> null
        }
    }

    fun roleGuideText(id: String): String {
        val guide = roleGuide(id) ?: return allGuidesText()
        return buildString {
            appendLine("${guide.title}")
            appendLine(guide.subtitle)
            appendLine()
            appendLine("MANDATE")
            appendLine(guide.mandate)
            appendLine()
            appendLine("CORE JOB DESCRIPTION")
            guide.coreJobDescription.forEach { appendLine("- $it") }
            appendLine()
            appendLine(if (guide.id == "SO") "LEVELS" else "CATEGORIES")
            guide.levelsOrCategories.forEach { appendLine("- $it") }
            appendLine()
            appendLine("MANDATORY REPORTS")
            guide.mandatoryReports.forEach { appendLine("- $it") }
            appendLine()
            appendLine("CORE LAWS")
            guide.coreLaws.forEach { appendLine("- $it") }
            appendLine()
            appendLine("Note: ${guide.verificationNote}")
        }.trim()
    }

    fun allGuidesText(): String = buildString {
        EHS_ROLE_GUIDES.forEach { guide ->
            appendLine(roleGuideText(guide.id))
            appendLine()
        }
        appendLine("CORE PHILIPPINE EHS LAWS")
        EHS_LAWS.forEach { law ->
            appendLine("${law.code}: ${law.title} — ${law.scope}")
        }
        appendLine()
        append("Field guide only. Verify final compliance against the facility ECC/PTO/DP and the latest DOLE and DENR-EMB issuances.")
    }.trim()

    // --- Local offline finding detection ---

    private data class LocalRule(
        val type: EhsFindingType,
        val title: String,
        val severity: String,
        val reference: String,
        val impact: String,
        val action: String,
        val keywords: List<String>
    )

    private val LOCAL_RULES: List<LocalRule> = listOf(
        // ENVIRONMENTAL
        LocalRule(
            EhsFindingType.ENVIRONMENTAL,
            "Oil, fuel, or chemical leak / missing secondary containment",
            SEVERITY_HIGH,
            "RA 6969; RA 9275; DENR-EMB DAO 2014-02",
            "Soil, groundwater, and waterway contamination; fire; chemical exposure.",
            "Stop the source. Contain with a spill kit. Check 110% secondary containment. Block drains. Dispose as hazardous waste and report significant spills to EMB.",
            listOf(
                "oil leak", "fuel leak", "diesel leak", "chemical leak", "oil spill", "fuel spill", "chemical spill",
                "spill", "leak", "secondary containment", "no containment", "no bund", "missing bund",
                "leaking drum", "drum leak", "tumagas", "tapon na langis", "langis"
            )
        ),
        LocalRule(
            EhsFindingType.ENVIRONMENTAL,
            "Improper solid waste segregation or open burning",
            SEVERITY_MEDIUM,
            "RA 9003 (Ecological Solid Waste Management Act); DENR-EMB DAO 2014-02",
            "Foul odor, pests, drainage blockage, air pollution, and community complaints.",
            "Segregate waste at source. Provide labeled bins and MRF. Stop open burning and open dumping. Arrange LGU or accredited collection.",
            listOf(
                "no segregation", "mixed waste", "open burning", "burning garbage", "burning waste", "open dump",
                "open dumping", "uncollected garbage", "garbage pile", "waste pile", "walang segregation",
                "tambak na basura", "basura", "waste segregation"
            )
        ),
        LocalRule(
            EhsFindingType.ENVIRONMENTAL,
            "Air emission / smoke from genset, boiler, or stack",
            SEVERITY_HIGH,
            "RA 8749 (Clean Air Act); DENR DAO 2000-81; DENR-EMB DAO 2014-02",
            "Respiratory illness, air pollution, nuisance, and possible permit violation.",
            "Stop abnormal emission or open burning. Check APSF, boiler, genset, and stack controls. Verify PTO Air and stack test. Report to EMB if needed.",
            listOf(
                "black smoke", "dark smoke", "smoke stack", "stack emission", "stack smoke", "genset smoke",
                "boiler smoke", "open burning", "burning waste", "burning garbage", "chimney smoke",
                "air pollution", "emission", "usok", "polusyon sa hangin"
            )
        ),
        LocalRule(
            EhsFindingType.ENVIRONMENTAL,
            "Wastewater / STP / WWTP / grease trap / effluent concern",
            SEVERITY_HIGH,
            "RA 9275 (Clean Water Act); DENR DAO 2016-08; DENR-EMB DAO 2014-02",
            "Water pollution, fish kill, foul odor, and health risk to the community.",
            "Stop untreated discharge. Check STP/WWTP, oil-water separator, and grease trap. Contain and treat. Verify Discharge Permit and monitor effluent.",
            listOf(
                "wastewater", "effluent", "stp", "wwtp", "grease trap", "oil-water separator", "oil water separator",
                "sewage", "black water", "untreated water", "sludge", "oil sheen", "discharge to river",
                "discharge to drainage", "maruming tubig", "polusyon sa tubig"
            )
        ),
        LocalRule(
            EhsFindingType.ENVIRONMENTAL,
            "Unlabeled hazardous waste / missing SDS / e-waste / used oil",
            SEVERITY_HIGH,
            "RA 6969; DENR DAO 2013-22; DENR-EMB DAO 2014-02",
            "Toxic exposure, chemical burn, fire, and illegal waste handling penalties.",
            "Label all waste with GHS labels. Keep an SDS binder on site. Segregate used oil, e-waste, and chemical waste. Store with containment and use a licensed TSD with manifest and COT.",
            listOf(
                "unlabeled waste", "unlabeled drum", "unlabeled hazwaste", "no label", "missing label",
                "no sds", "no msds", "missing sds", "sds binder", "e-waste", "electronic waste",
                "used oil", "waste oil", "hazardous waste", "hazwaste", "battery waste", "lead acid",
                "chemical waste", "solvent waste", "paint waste"
            )
        ),
        LocalRule(
            EhsFindingType.ENVIRONMENTAL,
            "Environmental permit, ECC/PTO/DP, or monitoring report gap",
            SEVERITY_HIGH,
            "PD 1586; RA 8749; RA 9275; RA 6969; DENR-EMB DAO 2014-02",
            "Fines, suspension of operation, and uncontrolled environmental impact.",
            "Check current ECC/CNC, PTO Air, Discharge Permit, HWID, SMR, and CMR. File renewal early and keep monitoring records.",
            listOf(
                "no permit", "expired permit", "no ecc", "expired ecc", "no pto", "expired pto",
                "no discharge permit", "expired discharge permit", "no hwid", "missing smr", "no smr",
                "expired smr", "missing cmr", "no cmr"
            )
        ),
        // SAFETY
        LocalRule(
            EhsFindingType.SAFETY,
            "Missing PPE (helmet, harness, goggles, gloves, safety shoes)",
            SEVERITY_HIGH,
            "OSHS Rule 1080 (Personal Protective Equipment); RA 11058; DOLE DO 198-18",
            "Head, eye, hand, foot, respiratory, or fall injury from workplace hazards.",
            "Stop the task. Issue the correct PPE. Check fit and condition. Train the worker on proper PPE use.",
            listOf(
                "no helmet", "no hard hat", "without helmet", "no ppe", "no harness", "no safety belt",
                "no vest", "no goggles", "no gloves", "no safety shoes", "no face shield", "no respirator",
                "ppe missing", "walang helmet", "walang ppe", "walang harness", "walang gloves"
            )
        ),
        LocalRule(
            EhsFindingType.SAFETY,
            "Exposed wire, damaged cord, or no LOTO",
            SEVERITY_HIGH,
            "OSHS Rule 1210 (Electrical Safety); RA 11058; DOLE DO 198-18",
            "Electric shock, electrocution, burns, or fire from arcing or overload.",
            "Isolate power. Apply lockout/tagout. Use a licensed electrician. Repair or replace damaged cords, add covers and grounding.",
            listOf(
                "exposed wire", "bare wire", "exposed live wire", "damaged cord", "damaged wire", "damaged outlet",
                "no loto", "no lockout", "lockout tagout", "lock out tag out", "octopus wiring",
                "overloaded extension", "overloaded outlet", "missing cover", "open panel", "spark",
                "kuryente", "nakalantad na wire", "loose wiring"
            )
        ),
        LocalRule(
            EhsFindingType.SAFETY,
            "Fall from height, unsafe scaffold, ladder, or missing handrail",
            SEVERITY_HIGH,
            "OSHS Rule 1410 (Construction Safety); RA 11058; DOLE DO 198-18",
            "Fatal or serious injury from a fall, or struck by falling tools or materials.",
            "Barricade the area. Install guardrails, handrails, covers, or safety nets. Use a harness with anchor. Inspect scaffold and ladder.",
            listOf(
                "fall from height", "no guardrail", "missing guardrail", "missing handrail", "no handrail",
                "unprotected edge", "open hole", "floor opening", "no safety net", "scaffold unsafe",
                "loose scaffold", "ladder unsafe", "damaged ladder", "roof edge", "working at height",
                "no harness", "nahulog", "fall risk"
            )
        ),
        LocalRule(
            EhsFindingType.SAFETY,
            "Slip, trip, or poor housekeeping",
            SEVERITY_MEDIUM,
            "OSHS Rule 1060 (Housekeeping); RA 11058; DOLE DO 198-18",
            "Slips, trips, falls, or cuts from sharp debris.",
            "Clean and dry the area. Put a wet floor sign. Clear walkways. Secure cables and remove debris.",
            listOf(
                "wet floor", "spill on floor", "slip hazard", "trip hazard", "loose cable", "cable across",
                "cluttered", "blocked aisle", "blocked walkway", "poor housekeeping", "debris",
                "nails on floor", "madulas", "nakaharang", "kalat"
            )
        ),
        LocalRule(
            EhsFindingType.SAFETY,
            "Blocked exit, fire extinguisher, or fire safety hazard",
            SEVERITY_HIGH,
            "OSHS Rule 1940 (Fire Protection and Prevention); RA 9514 (Fire Code); RA 11058",
            "Trapped workers, burns, smoke inhalation, or property loss in a fire.",
            "Clear exits and extinguisher access at once. Replace or refill extinguishers. Remove ignition sources and conduct fire drills.",
            listOf(
                "blocked exit", "blocked fire exit", "emergency exit blocked", "missing extinguisher",
                "no fire extinguisher", "expired extinguisher", "empty extinguisher", "blocked extinguisher",
                "fire hazard", "open flame", "flammable", "gas leak", "lpg leak", "fire exit",
                "walang fire extinguisher", "barado ang fire exit"
            )
        ),
        LocalRule(
            EhsFindingType.SAFETY,
            "Hot work, welding, or grinding without controls",
            SEVERITY_HIGH,
            "OSHS Rule 1100 (Hot Work); RA 9514 (Fire Code); RA 11058",
            "Fire, explosion, burns, eye injury, or toxic fume exposure.",
            "Stop hot work. Issue a Hot Work Permit. Remove combustibles, provide fire watch and extinguisher, use welding PPE and ventilation.",
            listOf(
                "hot work", "welding", "grinding", "cutting torch", "no fire watch", "no hot work permit",
                "sparks", "welding without", "pag-welding", "cutting metal"
            )
        ),
        LocalRule(
            EhsFindingType.SAFETY,
            "Unguarded machine or exposed moving parts",
            SEVERITY_HIGH,
            "OSHS Rule 1200 (Machine Guarding); RA 11058; DOLE DO 198-18",
            "Crushing, amputation, or entanglement in moving machine parts.",
            "Stop the machine and lock out. Install or repair the guard before use. Train the operator.",
            listOf(
                "missing guard", "no machine guard", "unguarded machine", "exposed gear", "exposed belt",
                "exposed blade", "rotating part", "pinch point", "machine guard damaged", "walang guard",
                "unguarded", "moving parts exposed"
            )
        ),
        LocalRule(
            EhsFindingType.SAFETY,
            "Unsafe lifting or rigging",
            SEVERITY_HIGH,
            "OSHS Rule 1220 (Lifting and Rigging); RA 11058; DOLE DO 198-18",
            "Struck-by, crushing, or dropped-load injury to workers and the public.",
            "Stop the lift. Use certified slings, shackles, hooks, and operator. Inspect lifting gear. Barricade the lifting zone and use a signalman.",
            listOf(
                "lifting", "rigging", "crane", "sling", "damaged sling", "chain block", "hoist",
                "shackle", "overloaded crane", "no inspection tag", "dropped load", "loose load"
            )
        ),
        LocalRule(
            EhsFindingType.SAFETY,
            "Confined space or excavation hazard",
            SEVERITY_HIGH,
            "OSHS Rule 1240 (Confined Space); OSHS Rule 1410 (Construction Safety); RA 11058",
            "Asphyxiation, toxic gas exposure, cave-in, or death.",
            "Do not enter. Test the atmosphere and use a permit, attendant, ventilation, harness, and rescue plan. Barricade, shore, and sign excavations.",
            listOf(
                "confined space", "entering tank", "manhole without", "no gas test", "no attendant",
                "excavation", "open trench", "no shoring", "trench collapse", "hukay", "unsecured excavation"
            )
        )
    )

    private fun matchesRule(rule: LocalRule, lower: String): Boolean =
        rule.keywords.any { kw ->
            if (kw.contains(" ")) lower.contains(kw)
            else Regex("(?<![a-z0-9])" + Regex.escape(kw) + "(?![a-z0-9])").containsMatchIn(lower)
        }

    private val INSPECTION_HINTS = listOf(
        "inspection", "inspect", "finding", "findings", "hazard", "unsafe", "violation", "audit",
        "check", "photo", "site walk", "compliance", "safety", "environmental", "environment", "ehs",
        "osh", "pco", "denr", "dole", "hazwaste", "ppe", "near miss", "accident"
    )

    fun looksLikeEhsInspection(text: String): Boolean {
        val q = text.trim().lowercase(Locale.US)
        if (q.isEmpty()) return false
        if (INSPECTION_HINTS.any { q.contains(it) }) return true
        if (detectEhsFindingsLocal(q).isNotEmpty()) return true
        return false
    }

    fun detectEhsFindingsLocal(text: String): List<DetectedEhsFinding> {
        val lower = text.lowercase(Locale.US).trim()
        if (lower.isEmpty()) return emptyList()
        val out = ArrayList<DetectedEhsFinding>()
        for (rule in LOCAL_RULES) {
            if (matchesRule(rule, lower)) {
                out.add(
                    DetectedEhsFinding(
                        type = rule.type,
                        title = rule.title,
                        severity = rule.severity,
                        reference = rule.reference,
                        hazardOrImpact = rule.impact,
                        correctiveAction = rule.action
                    )
                )
            }
            if (out.size >= 6) break
        }
        return out
    }

    // --- AI structured analyzer with strict JSON and offline fallback ---

    private fun normalizeSeverity(raw: String): String {
        val upper = raw.trim().uppercase(Locale.US)
        return when {
            upper.contains(SEVERITY_HIGH) || upper.contains("CRITICAL") -> SEVERITY_HIGH
            upper.contains(SEVERITY_MEDIUM) || upper.contains("MODERATE") -> SEVERITY_MEDIUM
            upper.contains(SEVERITY_LOW) -> SEVERITY_LOW
            else -> SEVERITY_MEDIUM
        }
    }

    private fun localFallback(text: String, note: String): EhsAnalysisResult {
        val findings = detectEhsFindingsLocal(text)
        val summary = if (findings.isEmpty()) {
            "No clear safety or environmental finding was detected by offline rules."
        } else {
            "Offline check found ${findings.size} safety or environmental finding${if (findings.size == 1) "" else "s"}."
        }
        return EhsAnalysisResult(summary, findings, offline = true, note = note)
    }

    private fun buildUserPrompt(text: String, hasImage: Boolean): String = buildString {
        appendLine("Inspect this workplace observation${if (hasImage) " and attached photo" else ""} under Philippine DOLE OSH (RA 11058 / OSHS) and DENR-EMB (DAO 2014-02) rules.")
        if (text.isNotBlank()) appendLine("Observation: $text")
        if (hasImage && text.isBlank()) appendLine("Observation: blank prompt. Inspect the photo for all visible safety and environmental findings.")
        appendLine()
        appendLine("Return ONLY valid JSON with this exact shape:")
        appendLine("{\"summary\":\"short summary\",\"findings\":[{\"type\":\"SAFETY or ENVIRONMENTAL\",\"title\":\"short finding title\",\"severity\":\"HIGH or MEDIUM or LOW\",\"reference\":\"exact PH law/rule reference\",\"hazardOrImpact\":\"hazard or impact\",\"correctiveAction\":\"actionable corrective action\"}]}")
        append("Return up to 6 findings. If the observation has both safety and environmental issues, return separate findings for each. If there is no clear finding, return findings as an empty array.")
    }

    private fun parseAiJson(raw: String): EhsAnalysisResult? {
        val text = raw.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        val jsonText = text.substring(start, end + 1)
        return try {
            val root = JSONObject(jsonText)
            val summary = root.optString("summary").trim()
            val arr = root.optJSONArray("findings") ?: JSONArray()
            val findings = ArrayList<DetectedEhsFinding>()
            for (i in 0 until arr.length()) {
                if (findings.size >= 6) break
                val obj = arr.optJSONObject(i) ?: continue
                val title = obj.optString("title").ifBlank { obj.optString("finding") }.trim()
                if (title.isEmpty()) continue
                val typeRaw = obj.optString("type").uppercase(Locale.US)
                val type = if (typeRaw.contains("ENV") || typeRaw.contains("POLLUTION") || typeRaw.contains("DENR")) {
                    EhsFindingType.ENVIRONMENTAL
                } else EhsFindingType.SAFETY
                val severity = normalizeSeverity(obj.optString("severity"))
                val reference = obj.optString("reference").ifBlank { obj.optString("regulation") }.trim()
                val hazard = obj.optString("hazardOrImpact").ifBlank { obj.optString("impact") }.trim()
                val action = obj.optString("correctiveAction").ifBlank { obj.optString("action") }.trim()
                findings.add(
                    DetectedEhsFinding(
                        type = type,
                        title = title,
                        severity = severity,
                        reference = reference.ifBlank {
                            if (type == EhsFindingType.ENVIRONMENTAL) "DENR-EMB DAO 2014-02; RA 9003 / RA 9275 / RA 8749 / RA 6969 (as applicable)"
                            else "RA 11058; DOLE DO 198-18; OSHS DO 13, s. 1998 (as applicable)"
                        },
                        hazardOrImpact = hazard.ifBlank { "Verify hazard and impact on site." },
                        correctiveAction = action.ifBlank { "Document the finding, notify the Safety Officer or PCO, and correct the cause." }
                    )
                )
            }
            EhsAnalysisResult(
                summary = summary.ifBlank {
                    if (findings.isEmpty()) "No clear finding returned by AI." else "AI detected ${findings.size} finding(s)."
                },
                findings = findings,
                offline = false,
                note = "Verify final compliance against the facility ECC/PTO/DP and current DOLE/DENR issuances."
            )
        } catch (ignored: Exception) {
            null
        }
    }

    private fun postGeminiGenerateContent(endpoint: String, body: String): Pair<Int, String> {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                setRequestProperty("Content-Type", "application/json")
                connectTimeout = 12000
                readTimeout = 30000
                doOutput = true
            }
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val raw = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            code to raw
        } catch (e: Exception) {
            0 to (e.message ?: "network error")
        } finally {
            try {
                conn?.disconnect()
            } catch (ignored: Exception) {
            }
        }
    }

    private fun extractTextFromGemini(raw: String): String = try {
        val parts = JSONObject(raw)
            .optJSONArray("candidates")
            ?.optJSONObject(0)
            ?.optJSONObject("content")
            ?.optJSONArray("parts")
        buildString {
            if (parts != null) {
                for (i in 0 until parts.length()) {
                    append(parts.optJSONObject(i)?.optString("text").orEmpty())
                }
            }
        }.trim()
    } catch (ignored: Exception) {
        ""
    }

    // Accepts observation text and optional Base64 image (JPEG/PNG/WebP).
    suspend fun analyzeWithAi(
        context: Context,
        text: String,
        imageBase64: String? = null,
        mimeType: String = "image/jpeg"
    ): EhsAnalysisResult = withContext(Dispatchers.IO) {
        val cleanText = text.trim()
        val image = imageBase64?.trim().orEmpty()
        if (image.isEmpty() && cleanText.isEmpty()) {
            return@withContext localFallback("", "No text or image supplied.")
        }
        if (!LlmClient.isOnline(context)) {
            return@withContext localFallback(cleanText, "Device is offline. Used local detection rules.")
        }
        val key = try {
            LlmClient.resolveGeminiKey(context)
        } catch (ignored: Exception) {
            ""
        }
        if (key.isBlank()) {
            return@withContext localFallback(cleanText, "No AI key is configured in secure settings. Used local detection rules.")
        }
        val savedModel = try {
            SecurePrefs.get(context, "llm_prefs").getString("model", LlmClient.DEFAULT_MODEL).orEmpty()
        } catch (ignored: Exception) {
            LlmClient.DEFAULT_MODEL
        }
        val models = listOf(
            LlmClient.normalizeModel(savedModel),
            LlmClient.DEFAULT_MODEL,
            "gemini-2.5-flash"
        ).distinct()
        val promptText = buildUserPrompt(cleanText, image.isNotEmpty())
        var lastError = "AI request failed."
        for (model in models) {
            val parts = JSONArray().put(JSONObject().put("text", promptText))
            if (image.isNotEmpty()) {
                val cleanMime = when {
                    mimeType.contains("png", true) -> "image/png"
                    mimeType.contains("webp", true) -> "image/webp"
                    else -> "image/jpeg"
                }
                parts.put(
                    JSONObject().put(
                        "inlineData",
                        JSONObject().put("mimeType", cleanMime).put("data", image)
                    )
                )
            }
            val body = JSONObject()
                .put(
                    "systemInstruction",
                    JSONObject().put(
                        "parts",
                        JSONArray().put(JSONObject().put("text", EHS_SYSTEM_PROMPT_SUMMARY + " Return strict JSON only for this analyzer call."))
                    )
                )
                .put(
                    "contents",
                    JSONArray().put(
                        JSONObject()
                            .put("role", "user")
                            .put("parts", parts)
                    )
                )
                .put(
                    "generationConfig",
                    JSONObject().put("temperature", 0.1).put("responseMimeType", "application/json")
                )
            val endpoint = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$key"
            val (code, raw) = postGeminiGenerateContent(endpoint, body.toString())
            if (code !in 200..299) {
                lastError = "HTTP $code ($model)"
                if (code == 404) continue
                if (code == 401 || code == 403) break
                continue
            }
            val aiText = extractTextFromGemini(raw)
            val parsed = parseAiJson(aiText)
            if (parsed != null) {
                // If the AI returned no findings but offline rules see clear ones, keep them as fallback.
                val local = detectEhsFindingsLocal(cleanText)
                if (parsed.findings.isEmpty() && local.isNotEmpty()) {
                    return@withContext EhsAnalysisResult(
                        summary = parsed.summary,
                        findings = local,
                        offline = true,
                        note = "AI returned no findings but offline rules matched. " + parsed.note
                    )
                }
                return@withContext parsed
            }
            lastError = "AI reply was not valid JSON."
        }
        localFallback(cleanText, "$lastError Used local detection rules.")
    }

    suspend fun analyzeBytesWithAi(
        context: Context,
        text: String,
        imageBytes: ByteArray?,
        mimeType: String = "image/jpeg"
    ): EhsAnalysisResult {
        val b64 = if (imageBytes != null && imageBytes.isNotEmpty()) {
            Base64.encodeToString(imageBytes, Base64.NO_WRAP)
        } else null
        return analyzeWithAi(context, text, b64, mimeType)
    }
}
