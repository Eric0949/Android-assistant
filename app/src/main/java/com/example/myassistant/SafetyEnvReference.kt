package com.example.myassistant

// Built-in Philippine Safety Officer (SO1-SO4) and Pollution Control Officer (PCO)
// reference: job descriptions, mandatory reports, and core law references.
// This is a field guide. Always check the latest DOLE and DENR-EMB issuances.
object SafetyEnvReference {
    const val CATEGORY_SAFETY = "SAFETY"
    const val CATEGORY_ENVIRONMENTAL = "ENVIRONMENTAL"

    data class RoleInfo(
        val id: String,
        val title: String,
        val level: String,
        val lawBasis: String,
        val training: String,
        val duties: List<String>,
        val reports: List<String>,
        val references: List<String>
    )

    data class LawRef(
        val code: String,
        val title: String,
        val scope: String,
        val keyPoints: List<String>
    )

    val roles: List<RoleInfo> = listOf(
        RoleInfo(
            id = "SO1",
            title = "Safety Officer 1 (SO1)",
            level = "Entry level. Low-risk establishment, small workforce.",
            lawBasis = "RA 11058 (OSH Law); DOLE DO 198-18 IRR, Rule on Safety Officer",
            training = "1-day Basic Occupational Safety and Health (BOSH) training recognized by DOLE.",
            duties = listOf(
                "Conduct daily safety and health inspection of work areas.",
                "Identify hazards and unsafe acts, then report them to the supervisor.",
                "Check that workers use the right PPE (helmet, vest, gloves, goggles, safety shoes).",
                "Record accidents, near misses, and unsafe conditions in the accident register.",
                "Give safety orientation and toolbox talks to workers.",
                "Support the OSH Program and the Safety and Health Committee.",
                "Post safety signs, first-aid reminders, and emergency contacts.",
                "Stop a task that is in immediate danger, then report to the safety head."
            ),
            reports = listOf(
                "Daily safety inspection log and hazard report.",
                "Accident / incident register and Work Accident/Incident Report (WAIR) support.",
                "Near-miss and corrective action tracker.",
                "Monthly Safety and Health Committee meeting input.",
                "PPE and toolbox-talk attendance records."
            ),
            references = listOf(
                "RA 11058: Occupational Safety and Health (OSH) Law",
                "DOLE DO 198-18: IRR of RA 11058",
                "DOLE DO 13, s. 1998: Occupational Safety and Health Standards (OSHS)"
            )
        ),
        RoleInfo(
            id = "SO2",
            title = "Safety Officer 2 (SO2)",
            level = "Low to medium risk. Small to medium workforce.",
            lawBasis = "RA 11058; DOLE DO 198-18 IRR",
            training = "2-day Basic Occupational Safety and Health (BOSH) training recognized by DOLE.",
            duties = listOf(
                "Implement the establishment OSH Program and safety rules.",
                "Lead hazard identification, risk assessment, and control (HIRAC).",
                "Conduct safety training, drills, and toolbox talks.",
                "Investigate accidents and near misses; track corrective actions until closed.",
                "Maintain OSH records: accident register, training logs, inspections, permits.",
                "Issue and monitor work permits for hot work, height work, and confined space.",
                "Coordinate with the Safety and Health Committee, first aiders, and fire brigade.",
                "Report serious accidents to the safety head and management at once."
            ),
            reports = listOf(
                "OSH Program and annual OSH plan.",
                "Work Accident/Incident Report (WAIR) for accidents and dangerous occurrences.",
                "Hazard and risk assessment register with corrective action status.",
                "Monthly Safety and Health Committee minutes and action items.",
                "Emergency drill and safety training reports."
            ),
            references = listOf(
                "RA 11058; DOLE DO 198-18",
                "OSHS DO 13, s. 1998 (Rule 1060 Housekeeping, Rule 1080 PPE, Rule 1210 Electrical, Rule 1940 Fire Protection)",
                "DOLE DO 13-17: OSH Guidelines for the Construction Industry"
            )
        ),
        RoleInfo(
            id = "SO3",
            title = "Safety Officer 3 (SO3)",
            level = "Medium to high risk. Larger workforce or high-hazard work.",
            lawBasis = "RA 11058; DOLE DO 198-18 IRR",
            training = "40-hour Basic Occupational Safety and Health (BOSH) training recognized by DOLE.",
            duties = listOf(
                "Manage the OSH Program and safety management system for the site.",
                "Review and approve risk assessments, safe work procedures, and permits.",
                "Advise management on OSH legal compliance and DOLE requirements.",
                "Investigate serious accidents and dangerous occurrences; prepare reports.",
                "Audit workplaces, contractors, and equipment; issue stop-work advice when needed.",
                "Plan emergency preparedness, first-aid, and fire response.",
                "Maintain OSH records and submit mandatory reports to DOLE.",
                "Train and supervise SO1 and SO2 safety officers."
            ),
            reports = listOf(
                "OSH Program, OSH manual, and annual OSH plan.",
                "Work Accident/Incident Report (WAIR): fatal or permanent-disability accidents reported to DOLE within 24 hours.",
                "Annual OSH performance report and accident/illness exposure data.",
                "Safety and Health Committee minutes and monthly reports.",
                "Risk assessment register, audit reports, and corrective action closure.",
                "Permit-to-work and contractor safety records."
            ),
            references = listOf(
                "RA 11058; DOLE DO 198-18",
                "OSHS DO 13, s. 1998 (Rule 1060, 1080, 1200 Machine Guarding, 1210 Electrical, 1410 Construction Safety, 1940 Fire Protection)",
                "RA 9514: Fire Code of the Philippines",
                "DOLE DO 13-17: Construction Safety Guidelines"
            )
        ),
        RoleInfo(
            id = "SO4",
            title = "Safety Officer 4 (SO4)",
            level = "Highest level. High-risk or large establishment, OSH head or consultant.",
            lawBasis = "RA 11058; DOLE DO 198-18 IRR",
            training = "Advanced DOLE-recognized OSH training beyond BOSH, with OSH experience.",
            duties = listOf(
                "Set the OSH policy, objectives, and strategic safety plan.",
                "Act as OSH head or consultant and lead the Safety and Health Committee.",
                "Ensure full legal compliance with RA 11058, DO 198-18, OSHS, and other OSH rules.",
                "Approve risk assessments, emergency plans, and major safety controls.",
                "Lead major accident investigations and root-cause analysis.",
                "Audit OSH performance, contractors, and safety management systems.",
                "Approve and submit mandatory DOLE reports and maintain OSH records.",
                "Build OSH capability of SO1-SO3 and all workers.",
                "Coordinate with management, DOLE, BFP, and emergency services."
            ),
            reports = listOf(
                "OSH Program and OSH management system documentation.",
                "Work Accident/Incident Report (WAIR): report fatal or permanent-disability accidents to DOLE within 24 hours.",
                "Annual Work Accident/Illness Exposure Data Report and annual OSH report.",
                "Annual medical report and OSH training records.",
                "Safety and Health Committee minutes and management review.",
                "Audit and inspection reports with corrective action closure.",
                "Emergency preparedness and drill reports."
            ),
            references = listOf(
                "RA 11058; DOLE DO 198-18",
                "OSHS DO 13, s. 1998",
                "RA 9514: Fire Code of the Philippines",
                "DOLE DO 13-17: Construction Safety Guidelines",
                "Philippine Labor Code (PD 442), Book IV, as amended"
            )
        ),
        RoleInfo(
            id = "PCO",
            title = "Pollution Control Officer (PCO)",
            level = "DENR-EMB accredited PCO for establishments with environmental aspects.",
            lawBasis = "DENR-EMB DAO 2014-02: Revised Guidelines in the Accreditation of Pollution Control Officers",
            training = "Required accredited PCO training and DENR-EMB accreditation under DAO 2014-02.",
            duties = listOf(
                "Monitor and ensure compliance with environmental laws, permits, and standards.",
                "Implement the environmental management and pollution control program.",
                "Operate and maintain pollution control facilities and monitoring equipment.",
                "Prepare and submit Self-Monitoring Reports (SMR) and Compliance Monitoring Reports (CMR).",
                "Apply for and renew permits: Permit to Operate (PTO), Discharge Permit, and others.",
                "Manage hazardous waste: registration, segregation, labeling, storage, transport, and manifests.",
                "Maintain air, water, noise, and waste monitoring records.",
                "Conduct environmental training and support emergency spill response.",
                "Liaise with DENR-EMB and report environmental incidents.",
                "Support EIA/ECC compliance and environmental audits."
            ),
            reports = listOf(
                "Self-Monitoring Report (SMR) with monitoring results, submitted on the DENR-EMB schedule.",
                "Compliance Monitoring Report (CMR) when required by the permit or EMB.",
                "Permit to Operate (PTO) and Discharge Permit applications and renewals.",
                "Hazardous Waste Generator's Registration and Hazardous Waste Manifests.",
                "Environmental Compliance Certificate (ECC) compliance and monitoring reports.",
                "Spill, leakage, and environmental incident reports.",
                "Environmental training and emergency drill records."
            ),
            references = listOf(
                "DENR-EMB DAO 2014-02: PCO Accreditation Guidelines",
                "PD 1586: Environmental Impact Statement (EIA/ECC)",
                "RA 8749: Philippine Clean Air Act of 1999",
                "RA 9275: Philippine Clean Water Act of 2004",
                "RA 6969: Toxic Substances and Hazardous and Nuclear Wastes Control Act",
                "RA 9003: Ecological Solid Waste Management Act of 2000"
            )
        )
    )

    val laws: List<LawRef> = listOf(
        LawRef(
            "RA 11058",
            "Occupational Safety and Health (OSH) Law",
            "Workplace safety and health in all establishments.",
            listOf(
                "Employer must set up an OSH Program and safety organization.",
                "Requires a Safety Officer and a Safety and Health Committee by risk and size.",
                "Requires risk assessment, PPE, safety training, and emergency preparedness.",
                "Requires accident reporting and imposes penalties for violations."
            )
        ),
        LawRef(
            "DOLE DO 198-18",
            "Implementing Rules and Regulations of RA 11058",
            "Rules for OSH Program, Safety Officers SO1-SO4, Safety Committee, and reports.",
            listOf(
                "Defines SO1 to SO4 qualification and training levels.",
                "Requires OSH Program, safety committee, and accident reporting.",
                "Requires Work Accident/Incident Report (WAIR) for serious accidents."
            )
        ),
        LawRef(
            "DOLE DO 13, s. 1998 (OSHS)",
            "Occupational Safety and Health Standards",
            "General workplace safety standards.",
            listOf(
                "Rule 1060 Housekeeping; Rule 1080 Personal Protective Equipment.",
                "Rule 1200 Machine Guarding; Rule 1210 Electrical Safety.",
                "Rule 1410 Construction Safety; Rule 1940 Fire Protection and Prevention."
            )
        ),
        LawRef(
            "DENR-EMB DAO 2014-02",
            "Revised Guidelines in the Accreditation of Pollution Control Officers",
            "PCO accreditation, duties, and mandatory environmental reports.",
            listOf(
                "Requires an accredited PCO for covered establishments.",
                "PCO monitors compliance, prepares SMR/CMR, and manages permits.",
                "PCO handles hazardous waste, monitoring records, and EMB coordination."
            )
        ),
        LawRef(
            "RA 8749",
            "Philippine Clean Air Act of 1999",
            "Air emissions and air quality.",
            listOf("No open burning; meet emission standards; permits and monitoring for sources.")
        ),
        LawRef(
            "RA 9275",
            "Philippine Clean Water Act of 2004",
            "Wastewater, effluent, and water quality.",
            listOf("No discharge without permit; meet effluent standards; monitor and report.")
        ),
        LawRef(
            "RA 6969",
            "Toxic Substances and Hazardous and Nuclear Wastes Control Act",
            "Hazardous waste and toxic chemicals.",
            listOf("Register as hazardous waste generator; use manifests; proper storage and disposal.")
        ),
        LawRef(
            "RA 9003",
            "Ecological Solid Waste Management Act of 2000",
            "Solid waste management.",
            listOf("Segregate at source; no open dumping; proper collection and disposal.")
        ),
        LawRef(
            "PD 1586",
            "Environmental Impact Statement System",
            "EIA/ECC requirement for projects.",
            listOf("Secure ECC before project operation; comply with ECC conditions.")
        ),
        LawRef(
            "RA 9514",
            "Fire Code of the Philippines",
            "Fire safety and prevention.",
            listOf("Keep exits clear; maintain fire extinguishers; fire safety permits and drills.")
        )
    )

    fun findRole(query: String): RoleInfo? {
        val q = query.lowercase()
        return when {
            q.contains("so4") || q.contains("safety officer 4") || q.contains("safety officer iv") -> roles.first { it.id == "SO4" }
            q.contains("so3") || q.contains("safety officer 3") || q.contains("safety officer iii") -> roles.first { it.id == "SO3" }
            q.contains("so2") || q.contains("safety officer 2") || q.contains("safety officer ii") -> roles.first { it.id == "SO2" }
            q.contains("so1") || q.contains("safety officer 1") || q.contains("safety officer i") -> roles.first { it.id == "SO1" }
            q.contains("pco") || q.contains("pollution control officer") || q.contains("pollution control") -> roles.first { it.id == "PCO" }
            q.contains("safety officer") || q.contains("so duties") || q.contains("so job") -> roles.first { it.id == "SO1" }
            else -> null
        }
    }

    fun findLaw(query: String): LawRef? {
        val q = query.lowercase()
        val aliases = mapOf(
            "RA 11058" to listOf("ra 11058", "ra11058", "osh law", "occupational safety and health law"),
            "DOLE DO 198-18" to listOf("do 198", "do198", "198-18", "irr of ra 11058"),
            "DOLE DO 13, s. 1998 (OSHS)" to listOf("oshs", "do 13", "do13", "occupational safety and health standards"),
            "DENR-EMB DAO 2014-02" to listOf("dao 2014-02", "dao 2014", "dao2014", "pco accreditation"),
            "RA 8749" to listOf("ra 8749", "clean air"),
            "RA 9275" to listOf("ra 9275", "clean water"),
            "RA 6969" to listOf("ra 6969", "hazardous waste law"),
            "RA 9003" to listOf("ra 9003", "solid waste law"),
            "PD 1586" to listOf("pd 1586", "eia", "ecc", "environmental impact"),
            "RA 9514" to listOf("ra 9514", "fire code")
        )
        for ((code, words) in aliases) {
            if (words.any { q.contains(it) }) return laws.firstOrNull { it.code == code }
        }
        return null
    }

    fun isReferenceQuery(text: String): Boolean {
        val q = text.lowercase().trim()
        if (q.isEmpty()) return false
        if (findRole(q) != null && (q.contains("dut") || q.contains("job") || q.contains("report") ||
                q.contains("responsib") || q.contains("guide") || q.contains("law") || q.contains("reference") ||
                q.contains("describe") || q.contains("what is") || q.contains("explain"))) return true
        if (findLaw(q) != null && (q.contains("reference") || q.contains("guide") || q.contains("law") ||
                q.contains("report") || q.contains("requirement") || q.contains("what is") ||
                q.contains("explain") || q.contains("dut"))) return true
        val exact = setOf(
            "safety officer guide", "so guide", "so1 so2 so3 so4", "so1-so4",
            "pco guide", "so and pco guide", "so pco guide", "safety and environmental guide",
            "safety and env guide", "safety officer job description", "pco job description",
            "safety officer duties", "pco duties", "safety officer reports", "pco reports",
            "safety and environmental reference", "safety reference guide", "so pco reference"
        )
        return exact.any { q.contains(it) }
    }

    fun roleText(role: RoleInfo): String = buildString {
        appendLine("${role.title}")
        appendLine("Level: ${role.level}")
        appendLine("Law basis: ${role.lawBasis}")
        appendLine("Training: ${role.training}")
        appendLine("Job description:")
        role.duties.forEach { appendLine("- $it") }
        appendLine("Mandatory reports:")
        role.reports.forEach { appendLine("- $it") }
        appendLine("Core law references:")
        role.references.forEach { appendLine("- $it") }
    }.trim()

    fun lawText(law: LawRef): String = buildString {
        appendLine("${law.code}: ${law.title}")
        appendLine("Scope: ${law.scope}")
        law.keyPoints.forEach { appendLine("- $it") }
    }.trim()

    fun guideText(): String = buildString {
        appendLine("SO & PCO FIELD REFERENCE GUIDE")
        appendLine("(Philippines - DOLE RA 11058 / OSHS and DENR-EMB DAO 2014-02)")
        appendLine()
        roles.forEach { role ->
            appendLine("=== ${role.title} ===")
            appendLine(roleText(role))
            appendLine()
        }
        appendLine("=== CORE LAWS ===")
        laws.forEach { law ->
            appendLine(lawText(law))
            appendLine()
        }
        append("This guide is for field reference only. Check the latest DOLE and DENR-EMB issuances for updates.")
    }

    fun referenceAnswer(text: String): String? {
        val q = text.lowercase().trim()
        if (q.isEmpty()) return null
        if (q == "so pco guide" || q == "so and pco guide" || q == "safety and env guide" ||
            q == "safety and environmental guide" || q == "safety reference guide" ||
            q == "so pco reference" || q == "safety officer guide") {
            return guideText()
        }
        val role = if (isReferenceQuery(q)) findRole(q) else null
        val law = if (role == null && isReferenceQuery(q)) findLaw(q) else null
        return when {
            role != null -> roleText(role)
            law != null -> lawText(law)
            isReferenceQuery(q) && (q.contains("so") || q.contains("safety officer")) -> guideText()
            else -> null
        }
    }
}
