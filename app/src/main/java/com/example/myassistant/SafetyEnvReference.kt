package com.example.myassistant

// Backward-compatible adapter. All Philippine SO/PCO knowledge now lives in
// EhsKnowledge.kt as the single source of truth.
object SafetyEnvReference {
    const val CATEGORY_SAFETY = EhsKnowledge.CATEGORY_SAFETY
    const val CATEGORY_ENVIRONMENTAL = EhsKnowledge.CATEGORY_ENVIRONMENTAL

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

    private val soGuide: EhsKnowledge.EhsRoleGuide
        get() = EhsKnowledge.EHS_ROLE_GUIDES.first { it.id == "SO" }
    private val pcoGuide: EhsKnowledge.EhsRoleGuide
        get() = EhsKnowledge.EHS_ROLE_GUIDES.first { it.id == "PCO" }

    val roles: List<RoleInfo> = run {
        val so = EhsKnowledge.EHS_ROLE_GUIDES.first { it.id == "SO" }
        val pco = EhsKnowledge.EHS_ROLE_GUIDES.first { it.id == "PCO" }
        val soRoles = EhsKnowledge.SO_LEVELS.map { level ->
            RoleInfo(
                id = level.id,
                title = level.title,
                level = level.scope,
                lawBasis = so.subtitle,
                training = level.qualification,
                duties = so.coreJobDescription,
                reports = so.mandatoryReports,
                references = so.coreLaws
            )
        }
        soRoles + RoleInfo(
            id = "PCO",
            title = pco.title,
            level = pco.mandate,
            lawBasis = pco.subtitle,
            training = EhsKnowledge.PCO_CATEGORIES.joinToString(" "),
            duties = pco.coreJobDescription,
            reports = pco.mandatoryReports,
            references = pco.coreLaws
        )
    }

    val laws: List<LawRef> = EhsKnowledge.EHS_LAWS.map {
        LawRef(it.code, it.title, it.scope, it.keyPoints)
    }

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
        appendLine("Training / qualification: ${role.training}")
        appendLine("Job description:")
        role.duties.forEach { appendLine("- $it") }
        appendLine("Mandatory reports:")
        role.reports.forEach { appendLine("- $it") }
        appendLine("Core law references:")
        role.references.forEach { appendLine("- $it") }
        val guide = if (role.id == "PCO") pcoGuide else soGuide
        appendLine("Note: ${guide.verificationNote}")
    }.trim()

    fun lawText(law: LawRef): String = buildString {
        appendLine("${law.code}: ${law.title}")
        appendLine("Scope: ${law.scope}")
        law.keyPoints.forEach { appendLine("- $it") }
    }.trim()

    fun guideText(): String = EhsKnowledge.allGuidesText()

    fun referenceAnswer(text: String): String? {
        val q = text.lowercase().trim()
        if (q.isEmpty()) return null
        if (q == "so pco guide" || q == "so and pco guide" || q == "safety and env guide" ||
            q == "safety and environmental guide" || q == "safety reference guide" ||
            q == "so pco reference" || q == "safety officer guide") {
            return guideText()
        }
        if (q == "so1 so2 so3 so4" || q == "so1-so4") return EhsKnowledge.roleGuideText("SO")
        val role = if (isReferenceQuery(q)) findRole(q) else null
        val law = if (role == null && isReferenceQuery(q)) findLaw(q) else null
        return when {
            role != null -> {
                if (role.id == "PCO" && (q.contains("pco job") || q.contains("pco duties") || q.contains("pco report") || q.contains("pco guide"))) {
                    EhsKnowledge.roleGuideText("PCO")
                } else if (role.id.startsWith("SO") && (q.contains("safety officer job") || q.contains("so duties") || q.contains("so job"))) {
                    EhsKnowledge.roleGuideText("SO")
                } else roleText(role)
            }
            law != null -> lawText(law)
            isReferenceQuery(q) && (q.contains("so") || q.contains("safety officer")) -> EhsKnowledge.roleGuideText("SO")
            else -> null
        }
    }
}
