package org.mekn.app

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger

// ---------- Data models ----------

data class Paper(
    val title: String, val authors: String, val journal: String, val year: String,
    val level: Level, val abstract: String, val url: String,
    /** True when the level was estimated from the title because the paper isn't tagged yet. */
    val estimated: Boolean = false
)

data class OutcomeResult(val title: String, val values: List<String>, val pValue: String)

data class Trial(
    val id: String, val title: String, val status: String, val phase: String,
    val conditions: String, val url: String,
    val enrollment: String, val primaryOutcome: String, val whyStopped: String, val completion: String,
    val hasResults: Boolean, val outcome: OutcomeResult?, val safety: List<String>,
    val countries: String
)

data class TrialSummary(val total: Int, val recruiting: Int, val trials: List<Trial>)

data class Compound(
    val cid: String, val formula: String, val weight: String, val iupac: String, val inchikey: String,
    val xlogp: String, val tpsa: String, val donors: String, val acceptors: String,
    val rotatable: String, val heavyAtoms: String, val exactMass: String, val complexity: String,
    val url: String
)

data class DrugLabel(
    val brand: String, val generic: String, val manufacturer: String,
    val uses: String, val warnings: String, val interactions: String, val contraindications: String,
    val adverseReactions: String, val dosing: String, val pregnancy: String,
    val boxedWarning: String = "", val dependence: String = "", val monitoring: String = "",
    val olderAdults: String = "", val children: String = "", val overdose: String = "",
    val mechanism: String = ""
) {
    /** True when the label has anything about long-term use. */
    val hasLongTerm: Boolean
        get() = listOf(boxedWarning, dependence, monitoring, olderAdults, children, overdose).any { it.isNotBlank() }
}

/** Seriousness of side-effect reports in FAERS. */
data class Seriousness(val serious: Int, val hospital: Int, val death: Int)

/** A medicine linked to a disease, with its highest development phase for that use (ChEMBL). */
data class TreatmentDrug(val name: String, val chemblId: String, val phase: Int, val indication: String)

/** What a medicine does: its approved and studied uses worldwide, and how it works (ChEMBL). */
data class DrugProfile(
    val name: String, val chemblId: String, val maxPhase: Int, val firstApproval: String,
    val uses: List<TreatmentDrug>, val mechanisms: List<String>, val atc: List<String>
)

/** Plain-language overview from MedlinePlus (US National Library of Medicine). */
data class HealthTopic(val title: String, val summary: String, val url: String, val mesh: List<String> = emptyList())

/** Side effects reported to the FDA (FAERS). Reports are not proof that the drug caused the effect. */
data class SideEffectReports(val totalReports: Int, val top: List<Tally>)

data class Approval(
    val appNo: String, val sponsor: String, val brand: String, val form: String,
    val marketing: String, val approvedOn: String
)
data class FdaApprovals(val total: Int, val items: List<Approval>)

data class Tally(val term: String, val count: Int)
data class Market(val categories: List<Tally>, val makers: List<Tally>, val forms: List<Tally>) {
    val total: Int get() = categories.sumOf { it.count }
}

data class Recall(val firm: String, val reason: String, val classification: String, val date: String, val status: String)
data class Recalls(val total: Int, val items: List<Recall>)

data class EvidenceCount(val level: Level, val label: String, val count: Int)

/** Evidence level derived from publication-type tags (not a quality appraisal). */
enum class Level(val code: String, val human: Boolean) {
    L2("L2", true),        // systematic review / meta-analysis
    L3("L3", true),        // clinical trial
    L4("L4", true),        // observational / case report
    REVIEW("Rev", false),  // narrative review, not graded
    OTHER("—", false)      // untagged or other study types
}

// ---------- Public APIs (free, no key needed) ----------

object Api {

    /** Folder for saved responses, so earlier searches still work offline. Set from MainActivity. */
    @Volatile var cacheDir: File? = null

    /** Counts answers served from the offline copy; screens compare before/after a search. */
    val cacheHits = AtomicInteger(0)

    fun init(dir: File) {
        cacheDir = File(dir, "menk-cache").apply { mkdirs() }
    }

    private fun cacheFile(url: String): File? {
        val dir = cacheDir ?: return null
        val hash = MessageDigest.getInstance("SHA-1").digest(url.toByteArray())
            .joinToString("") { "%02x".format(it) }
        return File(dir, hash)
    }

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    /** Optional free openFDA key, used only when building the offline pack (raises FDA rate limits). */
    @Volatile var apiKey: String? = null

    private const val NOT_FOUND = "NOTFOUND"

    /**
     * HTTP status (-1 = no connection) and the response text when successful.
     * Every answer is saved, keyed by URL, so the same search works offline later.
     * "Not found" answers are saved too, so offline the app can still say "not found".
     */
    private fun requestText(url: String, accept: String = "application/json"): Pair<Int, String?> = try {
        val realUrl = if (apiKey != null && url.startsWith("https://api.fda.gov")) "$url&api_key=$apiKey" else url
        val conn = URL(realUrl).openConnection() as HttpURLConnection
        conn.connectTimeout = 15000
        conn.readTimeout = 30000
        conn.setRequestProperty("Accept", accept)
        conn.setRequestProperty("User-Agent", "RENK/1.03 (Android; evidence research app)")
        val code = conn.responseCode
        val body = if (code in 200..299) conn.inputStream.bufferedReader().use { it.readText() } else null
        conn.disconnect()
        if (body != null) {
            try { cacheFile(url)?.writeText(body) } catch (e2: Exception) { }
        } else if (code == 404) {
            try { cacheFile(url)?.writeText(NOT_FOUND) } catch (e2: Exception) { }
        }
        code to body
    } catch (e: Exception) {
        // No connection: use the saved copy (from an earlier search or the built-in offline pack).
        val text = try { cacheFile(url)?.takeIf { it.exists() }?.readText() } catch (e2: Exception) { null }
        when {
            text == null -> -1 to null
            text == NOT_FOUND -> { cacheHits.incrementAndGet(); 404 to null }
            else -> { cacheHits.incrementAndGet(); 200 to text }
        }
    }

    /** Same as requestText, parsed as JSON. */
    private fun request(url: String): Pair<Int, JSONObject?> {
        val (code, text) = requestText(url)
        val json = try { text?.let { JSONObject(it) } } catch (e: Exception) { null }
        return if (text != null && json == null) -1 to null else code to json
    }

    private fun get(url: String): JSONObject? = request(url).second

    private fun JSONArray?.strings(): List<String> {
        if (this == null) return emptyList()
        return (0 until length()).map { optString(it) }.filter { it.isNotBlank() }
    }

    private fun JSONArray?.objects(): List<JSONObject> {
        if (this == null) return emptyList()
        return (0 until length()).mapNotNull { optJSONObject(it) }
    }

    private fun clean(s: String): String =
        s.replace(Regex("<[^>]+>"), "").replace(Regex("\\s+"), " ").trim()

    private fun ymd(s: String): String =
        if (s.length == 8 && s.all { it.isDigit() }) "${s.substring(0, 4)}-${s.substring(4, 6)}-${s.substring(6, 8)}" else s

    private fun levelOf(types: List<String>): Level {
        val t = types.map { it.lowercase() }
        return when {
            t.any { "meta-analysis" in it || "systematic review" in it } -> Level.L2
            t.any { "clinical trial" in it || "randomized controlled trial" in it } -> Level.L3
            t.any { "observational study" in it || "case report" in it } -> Level.L4
            t.any { it == "review" || it == "review-article" } -> Level.REVIEW
            else -> Level.OTHER
        }
    }

    /** For new papers without publication-type tags: estimate the study type from the title. */
    private fun levelFromTitle(title: String): Level? {
        val t = title.lowercase()
        return when {
            "meta-analysis" in t || "meta analysis" in t || "systematic review" in t -> Level.L2
            ("randomized" in t || "randomised" in t) && "trial" in t -> Level.L3
            "clinical trial" in t -> Level.L3
            "case report" in t || "cohort" in t || "case-control" in t || "cross-sectional" in t ||
                "observational" in t -> Level.L4
            else -> null
        }
    }

    // ----- Literature: Europe PMC (includes PubMed) -----

    /** country = null for worldwide, or a country name matched against author affiliations. */
    /**
     * reviews = true: open-access review articles only, the best papers for studying a topic
     * (they summarise the field and can be read free in full).
     */
    fun papers(
        q: String, country: String? = null, reviews: Boolean = false,
        filter: String? = null, pageSize: Int = 25
    ): List<Paper>? {
        var query = if (country == null) q else "($q) AND AFF:\"$country\""
        if (reviews) query = "($query) AND PUB_TYPE:\"Review\" AND OPEN_ACCESS:y"
        if (filter != null) query = "($query) AND $filter"
        val root = get(
            "https://www.ebi.ac.uk/europepmc/webservices/rest/search" +
                "?query=${enc(query)}&format=json&resultType=core&pageSize=$pageSize"
        ) ?: return null
        return root.optJSONObject("resultList")?.optJSONArray("result").objects().map { o ->
            val tagged = levelOf(o.optJSONObject("pubTypeList")?.optJSONArray("pubType").strings())
            val guess = if (tagged == Level.OTHER) levelFromTitle(o.optString("title")) else null
            Paper(
                title = clean(o.optString("title")),
                authors = o.optString("authorString"),
                journal = o.optJSONObject("journalInfo")?.optJSONObject("journal")?.optString("title") ?: "",
                year = o.optString("pubYear"),
                level = tagged.takeIf { it != Level.OTHER } ?: guess ?: Level.OTHER,
                estimated = tagged == Level.OTHER && guess != null,
                abstract = clean(o.optString("abstractText")),
                url = "https://europepmc.org/article/${o.optString("source")}/${o.optString("id")}"
            )
        }
    }

    fun evidenceMap(q: String): List<EvidenceCount>? {
        val rows = listOf(
            Triple(Level.L2, "Systematic reviews & meta-analyses",
                "(PUB_TYPE:\"Systematic Review\" OR PUB_TYPE:\"Meta-Analysis\")"),
            Triple(Level.L3, "Clinical trial reports", "PUB_TYPE:\"Clinical Trial\""),
            Triple(Level.L4, "Observational studies", "PUB_TYPE:\"Observational Study\""),
            Triple(Level.REVIEW, "Reviews (not graded)", "PUB_TYPE:\"Review\""),
            Triple(Level.OTHER, "All publications", "")
        )
        return rows.map { (level, label, filter) ->
            val query = if (filter.isEmpty()) q else "($q) AND $filter"
            val root = get(
                "https://www.ebi.ac.uk/europepmc/webservices/rest/search" +
                    "?query=${enc(query)}&format=json&resultType=idlist&pageSize=1"
            ) ?: return null
            EvidenceCount(level, label, root.optInt("hitCount", 0))
        }
    }

    // ----- Clinical trials: ClinicalTrials.gov API v2, including posted results -----

    /** country = null for worldwide, or a country name for studies with sites there. */
    fun trials(q: String, country: String? = null): TrialSummary? {
        val base = "https://clinicaltrials.gov/api/v2/studies?query.term=${enc(q)}&countTotal=true" +
            (if (country == null) "" else "&query.locn=${enc(country)}")
        val root = get("$base&pageSize=15") ?: return null
        val recruiting = get("$base&pageSize=1&filter.overallStatus=RECRUITING")?.optInt("totalCount", 0) ?: 0
        val list = root.optJSONArray("studies").objects().mapNotNull { study ->
            val ps = study.optJSONObject("protocolSection") ?: return@mapNotNull null
            val rs = study.optJSONObject("resultsSection")
            val idm = ps.optJSONObject("identificationModule")
            val sm = ps.optJSONObject("statusModule")
            val dm = ps.optJSONObject("designModule")
            val id = idm?.optString("nctId") ?: ""
            val enrol = dm?.optJSONObject("enrollmentInfo")
            Trial(
                id = id,
                title = idm?.optString("briefTitle") ?: "",
                status = (sm?.optString("overallStatus") ?: "").replace('_', ' ').lowercase()
                    .replaceFirstChar { it.uppercase() },
                phase = dm?.optJSONArray("phases").strings()
                    .joinToString(", ") { it.replace("EARLY_", "Early ").replace("PHASE", "Phase ").replace("NA", "Not applicable") }
                    .ifBlank { dm?.optString("studyType") ?: "" },
                conditions = ps.optJSONObject("conditionsModule")?.optJSONArray("conditions").strings()
                    .take(3).joinToString(", "),
                url = "https://clinicaltrials.gov/study/$id",
                enrollment = enrol?.let {
                    val n = it.optInt("count", -1)
                    if (n < 0) "" else "$n participants (${it.optString("type").lowercase().ifBlank { "count" }})"
                } ?: "",
                primaryOutcome = ps.optJSONObject("outcomesModule")?.optJSONArray("primaryOutcomes")
                    ?.optJSONObject(0)?.optString("measure") ?: "",
                whyStopped = sm?.optString("whyStopped") ?: "",
                completion = sm?.optJSONObject("completionDateStruct")?.optString("date") ?: "",
                hasResults = study.optBoolean("hasResults", rs != null),
                outcome = rs?.let { primaryResult(it) },
                safety = rs?.let { seriousEvents(it) } ?: emptyList(),
                countries = ps.optJSONObject("contactsLocationsModule")?.optJSONArray("locations").objects()
                    .map { it.optString("country") }.filter { it.isNotBlank() }.distinct().let { list ->
                        if (list.size > 6) list.take(6).joinToString(", ") + " +${list.size - 6} more" else list.joinToString(", ")
                    }
            )
        }
        return TrialSummary(root.optInt("totalCount", list.size), recruiting, list)
    }

    private fun primaryResult(rs: JSONObject): OutcomeResult? {
        val m = rs.optJSONObject("outcomeMeasuresModule")?.optJSONArray("outcomeMeasures").objects()
            .firstOrNull { it.optString("type") == "PRIMARY" } ?: return null
        val names = m.optJSONArray("groups").objects().associate { it.optString("id") to it.optString("title") }
        val unit = m.optString("unitOfMeasure")
        val values = m.optJSONArray("classes")?.optJSONObject(0)?.optJSONArray("categories")?.optJSONObject(0)
            ?.optJSONArray("measurements").objects().mapNotNull { x ->
                val v = x.optString("value")
                if (v.isBlank()) null else "${names[x.optString("groupId")] ?: x.optString("groupId")}: $v $unit".trim()
            }
        val p = m.optJSONArray("analyses")?.optJSONObject(0)?.optString("pValue") ?: ""
        return OutcomeResult(m.optString("title"), values.take(4), p)
    }

    private fun seriousEvents(rs: JSONObject): List<String> =
        rs.optJSONObject("adverseEventsModule")?.optJSONArray("eventGroups").objects().mapNotNull { g ->
            val affected = g.optInt("seriousNumAffected", -1)
            val atRisk = g.optInt("seriousNumAtRisk", -1)
            if (affected < 0 || atRisk <= 0) null
            else "${g.optString("title")}: $affected of $atRisk had a serious adverse event"
        }.take(4)

    // ----- Chemistry: PubChem -----

    fun compound(name: String): Compound? {
        val path = enc(name.trim()).replace("+", "%20")
        val props = "MolecularFormula,MolecularWeight,IUPACName,InChIKey,XLogP,TPSA," +
            "HBondDonorCount,HBondAcceptorCount,RotatableBondCount,HeavyAtomCount,ExactMass,Complexity"
        val root = get("https://pubchem.ncbi.nlm.nih.gov/rest/pug/compound/name/$path/property/$props/JSON")
            ?: return null
        val p = root.optJSONObject("PropertyTable")?.optJSONArray("Properties")?.optJSONObject(0) ?: return null
        val cid = p.optString("CID")
        return Compound(
            cid = cid, formula = p.optString("MolecularFormula"), weight = p.optString("MolecularWeight"),
            iupac = p.optString("IUPACName"), inchikey = p.optString("InChIKey"),
            xlogp = p.optString("XLogP"), tpsa = p.optString("TPSA"),
            donors = p.optString("HBondDonorCount"), acceptors = p.optString("HBondAcceptorCount"),
            rotatable = p.optString("RotatableBondCount"), heavyAtoms = p.optString("HeavyAtomCount"),
            exactMass = p.optString("ExactMass"), complexity = p.optString("Complexity"),
            url = "https://pubchem.ncbi.nlm.nih.gov/compound/$cid"
        )
    }

    /** 2D structure drawing (PNG bytes) from PubChem. Null = unavailable. */
    fun structurePng(cid: String): ByteArray? = try {
        val conn = URL("https://pubchem.ncbi.nlm.nih.gov/rest/pug/compound/cid/$cid/PNG?image_size=large")
            .openConnection() as HttpURLConnection
        conn.connectTimeout = 15000
        conn.readTimeout = 30000
        conn.setRequestProperty("User-Agent", "RENK/1.03 (Android; evidence research app)")
        val bytes = if (conn.responseCode in 200..299) conn.inputStream.use { it.readBytes() } else null
        conn.disconnect()
        if (bytes != null) {
            try { cacheFile("png:$cid")?.writeBytes(bytes) } catch (e2: Exception) { }
        }
        bytes
    } catch (e: Exception) {
        try { cacheFile("png:$cid")?.takeIf { it.exists() }?.readBytes() } catch (e2: Exception) { null }
    }

    private val SALT_WORDS = setOf(
        "saccharate", "aspartate", "sulfate", "sulphate", "hydrochloride", "hcl", "hydrobromide", "sodium",
        "potassium", "calcium", "magnesium", "maleate", "mesylate", "besylate", "tartrate", "bitartrate",
        "citrate", "phosphate", "acetate", "succinate", "fumarate", "bromide", "chloride", "monohydrate",
        "dihydrate", "trihydrate", "anhydrous", "hyclate", "extended-release", "er", "xr", "tablets", "capsules"
    )

    /**
     * Chemical records for a search. Works for single compounds ("caffeine") and for brand names
     * or combinations ("Adderall"), using the US label's generic name to find each active ingredient.
     * Returns the compounds and a note on how they were found.
     */
    fun resolveCompounds(name: String): Pair<List<Compound>, String>? {
        compound(name)?.let { return listOf(it) to "" }
        val generic = label(name)?.generic ?: return emptyList<Compound>() to ""
        val parts = generic.lowercase().split(",", " and ", "/", ";", "+")
            .map { part -> part.split(" ").filter { it.isNotBlank() && it !in SALT_WORDS }.joinToString(" ").trim() }
            .filter { it.length > 2 }
            .distinct()
            .take(4)
        val found = parts.mapNotNull { compound(it) }.distinctBy { it.cid }
        val note = if (found.isEmpty()) "" else
            "\"$name\" is a product name. Its active ingredients from the US label: ${parts.joinToString(", ")}."
        return found to note
    }

    // ----- FDA: openFDA -----
    // openFDA answers 404 when nothing matches, so 404 = "not in database", -1 or 5xx = connection problem.

    private fun fda(endpoint: String, field: String, name: String, extra: String): Pair<Int, JSONObject?> {
        val search = enc("$field:\"${name.trim()}\"")
        return request("https://api.fda.gov/drug/$endpoint.json?search=$search$extra")
    }

    private fun failed(code: Int) = code == -1 || code >= 500

    /** Official US drug label. Null = not found or connection problem. */
    fun label(name: String): DrugLabel? {
        for (field in listOf("openfda.generic_name", "openfda.brand_name")) {
            val r = fda("label", field, name, "&limit=1").second
                ?.optJSONArray("results")?.optJSONObject(0) ?: continue
            fun first(vararg keys: String): String =
                keys.firstNotNullOfOrNull { k -> r.optJSONArray(k)?.optString(0)?.takeIf { it.isNotBlank() } } ?: ""
            val o = r.optJSONObject("openfda")
            return DrugLabel(
                brand = o?.optJSONArray("brand_name")?.optString(0) ?: "",
                generic = o?.optJSONArray("generic_name")?.optString(0) ?: "",
                manufacturer = o?.optJSONArray("manufacturer_name")?.optString(0) ?: "",
                uses = clean(first("indications_and_usage", "purpose")).take(700),
                warnings = clean(first("boxed_warning", "warnings", "warnings_and_cautions")).take(700),
                interactions = clean(first("drug_interactions", "ask_doctor_or_pharmacist")).take(900),
                contraindications = clean(first("contraindications", "do_not_use")).take(600),
                adverseReactions = clean(first("adverse_reactions")).take(1200),
                dosing = clean(first("dosage_and_administration", "directions")).take(1500),
                pregnancy = clean(first("pregnancy", "pregnancy_or_breast_feeding", "use_in_specific_populations")).take(700),
                boxedWarning = clean(first("boxed_warning")).take(900),
                dependence = clean(first("drug_abuse_and_dependence", "dependence", "abuse")).take(900),
                monitoring = clean(first("laboratory_tests", "information_for_patients")).take(900),
                olderAdults = clean(first("geriatric_use")).take(700),
                children = clean(first("pediatric_use")).take(700),
                overdose = clean(first("overdosage")).take(700),
                mechanism = clean(first("mechanism_of_action", "clinical_pharmacology")).take(700)
            )
        }
        return null
    }

    /** Most-reported side effects in the FDA Adverse Event Reporting System (FAERS). */
    fun sideEffects(name: String): SideEffectReports? {
        var field = "generic_name"
        var (code, root) = fdaEvent(name, field, "&count=patient.reaction.reactionmeddrapt.exact&limit=15")
        if (failed(code)) return null
        if (root == null) {
            field = "brand_name"
            val second = fdaEvent(name, field, "&count=patient.reaction.reactionmeddrapt.exact&limit=15")
            if (failed(second.first)) return null
            root = second.second
        }
        if (root == null) return SideEffectReports(0, emptyList())
        val top = root.optJSONArray("results").objects().map {
            Tally(it.optString("term").lowercase().replaceFirstChar { c -> c.uppercase() }, it.optInt("count"))
        }
        val total = fdaEvent(name, field, "&limit=1").second
            ?.optJSONObject("meta")?.optJSONObject("results")?.optInt("total", 0) ?: 0
        return SideEffectReports(total, top)
    }

    private fun fdaEvent(name: String, field: String, extra: String): Pair<Int, JSONObject?> {
        val search = enc("patient.drug.openfda.$field:\"${name.trim()}\"")
        return request("https://api.fda.gov/drug/event.json?search=$search$extra")
    }

    /** Drugs@FDA approvals. total = 0 means not found in FDA's approved-drug database. */
    fun approvals(name: String): FdaApprovals? {
        for (field in listOf("openfda.generic_name", "openfda.brand_name")) {
            val (code, root) = fda("drugsfda", field, name, "&limit=10")
            if (failed(code)) return null
            if (root == null) continue
            val items = root.optJSONArray("results").objects().map { a ->
                val prod = a.optJSONArray("products")?.optJSONObject(0)
                val orig = a.optJSONArray("submissions").objects().firstOrNull {
                    it.optString("submission_type") == "ORIG" && it.optString("submission_status") == "AP"
                }
                Approval(
                    appNo = a.optString("application_number"),
                    sponsor = a.optString("sponsor_name"),
                    brand = prod?.optString("brand_name") ?: "",
                    form = listOf(prod?.optString("dosage_form") ?: "", prod?.optString("route") ?: "")
                        .filter { it.isNotBlank() }.joinToString(", ").lowercase(),
                    marketing = prod?.optString("marketing_status") ?: "",
                    approvedOn = ymd(orig?.optString("submission_status_date") ?: "")
                )
            }
            val total = root.optJSONObject("meta")?.optJSONObject("results")?.optInt("total", items.size) ?: items.size
            return FdaApprovals(total, items)
        }
        return FdaApprovals(0, emptyList())
    }

    /** Products on the US market (NDC directory), counted across all listings. */
    fun market(name: String): Market? {
        fun tally(field: String, countField: String, limit: Int): List<Tally>? {
            val (code, root) = fda("ndc", field, name, "&count=$countField&limit=$limit")
            if (failed(code)) return null
            return root?.optJSONArray("results").objects().map { Tally(it.optString("term"), it.optInt("count")) }
        }
        // Try the generic name first, then the brand name (e.g. "Adderall").
        for (field in listOf("generic_name", "brand_name")) {
            val categories = tally(field, "marketing_category.exact", 20) ?: return null
            if (categories.isEmpty()) continue
            val makers = tally(field, "labeler_name.exact", 8) ?: return null
            val forms = tally(field, "dosage_form.exact", 6) ?: return null
            return Market(categories, makers, forms)
        }
        return Market(emptyList(), emptyList(), emptyList())
    }

    /** Manufacturing recalls (FDA enforcement reports), newest first. */
    fun recalls(name: String): Recalls? {
        val (code, root) = fda("enforcement", "product_description", name, "&sort=report_date:desc&limit=6")
        if (failed(code)) return null
        if (root == null) return Recalls(0, emptyList())
        val items = root.optJSONArray("results").objects().map { r ->
            Recall(
                firm = r.optString("recalling_firm"),
                reason = clean(r.optString("reason_for_recall")).take(300),
                classification = r.optString("classification"),
                date = ymd(r.optString("report_date")),
                status = r.optString("status")
            )
        }
        val total = root.optJSONObject("meta")?.optJSONObject("results")?.optInt("total", items.size) ?: items.size
        return Recalls(total, items)
    }

    // ----- Side-effect seriousness (FAERS) -----

    /** How many FAERS reports were serious, led to hospital, or involved a death. */
    fun seriousness(name: String): Seriousness? {
        for (field in listOf("generic_name", "brand_name")) {
            fun count(extra: String): Int? {
                val q = enc("patient.drug.openfda.$field:\"${name.trim()}\"$extra")
                val (code, root) = request("https://api.fda.gov/drug/event.json?search=$q&limit=1")
                if (failed(code)) return null
                return root?.optJSONObject("meta")?.optJSONObject("results")?.optInt("total", 0) ?: 0
            }
            val serious = count(" AND serious:1") ?: return null
            if (serious == 0) continue
            val hospital = count(" AND seriousnesshospitalization:1") ?: 0
            val death = count(" AND seriousnessdeath:1") ?: 0
            return Seriousness(serious, hospital, death)
        }
        return Seriousness(0, 0, 0)
    }

    // ----- Treatments: ChEMBL (EMBL-EBI, worldwide approvals and trials) -----

    private const val CHEMBL = "https://www.ebi.ac.uk/chembl/api/data"

    private fun phaseOf(o: JSONObject, key: String): Int =
        o.optString(key).toDoubleOrNull()?.toInt() ?: 0

    /** ChEMBL id -> preferred name, for up to 50 ids in one call. */
    private fun chemblNames(ids: List<String>): Map<String, String> {
        if (ids.isEmpty()) return emptyMap()
        val root = get("$CHEMBL/molecule.json?molecule_chembl_id__in=${ids.take(50).joinToString(",")}&limit=50")
            ?: return emptyMap()
        return root.optJSONArray("molecules").objects().associate {
            it.optString("molecule_chembl_id") to it.optString("pref_name").ifBlank { it.optString("molecule_chembl_id") }
        }
    }

    /**
     * Medicines approved (phase 4) or in clinical trials (phase 2–3) for a disease, worldwide.
     * Source: ChEMBL drug indications, curated from regulators (FDA, EMA, others) and trial registries.
     */
    fun treatments(disease: String): List<TreatmentDrug>? {
        val q = enc(disease.trim())
        val root = get("$CHEMBL/drug_indication.json?mesh_heading__icontains=$q&max_phase_for_ind__gte=2&limit=200")
            ?: return null
        val rows = root.optJSONArray("drug_indications").objects()
        // keep the highest phase per medicine
        val best = rows.groupBy { it.optString("molecule_chembl_id") }
            .mapValues { (_, v) -> v.maxByOrNull { phaseOf(it, "max_phase_for_ind") }!! }
        val names = chemblNames(best.keys.toList())
        return best.values.map {
            val id = it.optString("molecule_chembl_id")
            TreatmentDrug(
                name = (names[id] ?: id).lowercase().replaceFirstChar { c -> c.uppercase() },
                chemblId = id,
                phase = phaseOf(it, "max_phase_for_ind"),
                indication = it.optString("mesh_heading").ifBlank { it.optString("efo_term") }
            )
        }.sortedWith(compareByDescending<TreatmentDrug> { it.phase }.thenBy { it.name })
    }

    /** A medicine's uses worldwide (approved and studied) and how it works. */
    fun drugProfile(name: String): DrugProfile? {
        val search = get("$CHEMBL/molecule/search.json?q=${enc(name.trim())}&limit=5") ?: return null
        val mol = search.optJSONArray("molecules").objects()
            .maxByOrNull { phaseOf(it, "max_phase") } ?: return null
        val id = mol.optString("molecule_chembl_id")
        val ind = get("$CHEMBL/drug_indication.json?molecule_chembl_id=$id&limit=100")
            ?.optJSONArray("drug_indications").objects()
            .map {
                TreatmentDrug(
                    name = it.optString("mesh_heading").ifBlank { it.optString("efo_term") },
                    chemblId = id, phase = phaseOf(it, "max_phase_for_ind"),
                    indication = it.optString("mesh_heading")
                )
            }
            .filter { it.name.isNotBlank() }
            .groupBy { it.name.lowercase() }.map { (_, v) -> v.maxByOrNull { it.phase }!! }
            .sortedWith(compareByDescending<TreatmentDrug> { it.phase }.thenBy { it.name })
        val mech = get("$CHEMBL/mechanism.json?molecule_chembl_id=$id&limit=20")
            ?.optJSONArray("mechanisms").objects()
            .map { it.optString("mechanism_of_action") }.filter { it.isNotBlank() }.distinct()
        return DrugProfile(
            name = mol.optString("pref_name").ifBlank { name },
            chemblId = id,
            maxPhase = phaseOf(mol, "max_phase"),
            firstApproval = mol.optString("first_approval").takeIf { it.isNotBlank() && it != "null" } ?: "",
            uses = ind,
            mechanisms = mech,
            atc = mol.optJSONArray("atc_classifications").strings()
        )
    }

    // ----- Treatments listed on US labels (openFDA) -----

    /** Generic medicines whose official US label lists this condition under approved uses. */
    fun labelTreatments(condition: String): List<Tally>? {
        val q = enc("indications_and_usage:\"${condition.trim()}\"")
        val (code, root) = request("https://api.fda.gov/drug/label.json?search=$q&count=openfda.generic_name.exact&limit=40")
        if (failed(code)) return null
        return root?.optJSONArray("results").objects().map {
            Tally(it.optString("term").lowercase().replaceFirstChar { c -> c.uppercase() }, it.optInt("count"))
        }
    }

    // ----- Plain-language overview: MedlinePlus (NLM) -----

    /** Best-matching MedlinePlus health topic: what it is, symptoms, diagnosis and treatment, in plain words. */
    fun healthTopic(term: String): HealthTopic? {
        val url = "https://wsearch.nlm.nih.gov/ws/query?db=healthTopics&term=${enc(term.trim())}&retmax=1&tool=renk"
        val (code, xml) = requestText(url, "application/xml")
        if (failed(code)) return null
        if (xml == null) return HealthTopic("", "", "")
        val doc = Regex("<document[^>]*url=\"([^\"]+)\"[^>]*>(.*?)</document>", RegexOption.DOT_MATCHES_ALL)
            .find(xml) ?: return HealthTopic("", "", "")
        fun content(name: String): String =
            Regex("<content name=\"$name\">(.*?)</content>", RegexOption.DOT_MATCHES_ALL)
                .find(doc.groupValues[2])?.groupValues?.get(1) ?: ""
        fun plain(x: String): String = x
            .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'")
            .replace(Regex("</(p|li|h3)>"), "\n").replace(Regex("<li>"), "• ")
            .replace(Regex("<[^>]+>"), "").replace("&amp;", "&")
            .lines().map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n")
        val mesh = Regex("<content name=\"mesh\">(.*?)</content>", RegexOption.DOT_MATCHES_ALL)
            .findAll(doc.groupValues[2]).map { plain(it.groupValues[1]) }.filter { it.isNotBlank() }.distinct().toList()
        return HealthTopic(plain(content("title")), plain(content("FullSummary")).take(4000), doc.groupValues[1], mesh)
    }

    // ----- Treatment guidelines and long-term safety research (Europe PMC) -----

    /** Clinical practice guidelines: how doctors are advised to treat a condition. */
    fun guidelines(q: String): List<Paper>? =
        papers(q, filter = "(PUB_TYPE:\"Practice Guideline\" OR PUB_TYPE:\"Guideline\")", pageSize = 12)

    /** Research on long-term use and long-term safety. */
    fun longTermResearch(q: String): List<Paper>? =
        papers(q, filter = "(\"long-term\" OR \"long term\") AND (safety OR \"adverse effects\" OR \"side effects\")", pageSize = 10)

    // ----- Treatments: RxClass / MED-RT (US National Library of Medicine) -----

    private const val RXCLASS = "https://rxnav.nlm.nih.gov/REST/rxclass"

    /**
     * Medicines that "may treat" a disease according to MED-RT. MED-RT uses exact MeSH disease names,
     * so we try the search words and the MeSH headings MedlinePlus gives for the topic.
     */
    fun rxMayTreat(disease: String, meshHints: List<String> = emptyList()): List<String>? {
        var anyAnswer = false
        for (name in (listOf(disease.trim()) + meshHints).distinctBy { it.lowercase() }.take(4)) {
            val (code, root) = request("$RXCLASS/class/byName.json?className=${enc(name)}&classTypes=DISEASE")
            if (failed(code)) continue
            anyAnswer = true
            val classId = root?.optJSONObject("rxclassMinConceptList")?.optJSONArray("rxclassMinConcept")
                ?.optJSONObject(0)?.optString("classId")?.takeIf { it.isNotBlank() } ?: continue
            val members = get("$RXCLASS/classMembers.json?classId=$classId&relaSource=MEDRT&rela=may_treat")
                ?.optJSONObject("drugMemberGroup")?.optJSONArray("drugMember").objects()
                .mapNotNull { it.optJSONObject("minConcept") }
                .filter { it.optString("tty") == "IN" }
                .map { it.optString("name").replaceFirstChar { c -> c.uppercase() } }
                .distinct().sorted()
            if (members.isNotEmpty()) return members
        }
        return if (anyAnswer) emptyList() else null
    }

    /** Conditions a medicine "may treat" or "may prevent" according to MED-RT. */
    fun rxDrugUses(drug: String): List<String>? {
        val (code, root) = request("$RXCLASS/class/byDrugName.json?drugName=${enc(drug.trim())}" +
            "&relaSource=MEDRT&relas=${enc("may_treat may_prevent")}")
        if (failed(code)) return null
        return root?.optJSONObject("rxclassDrugInfoList")?.optJSONArray("rxclassDrugInfo").objects()
            .mapNotNull { info ->
                val name = info.optJSONObject("rxclassMinConceptItem")?.optString("className") ?: return@mapNotNull null
                if (info.optString("rela") == "may_prevent") "$name (prevention)" else name
            }
            .distinct().sorted()
    }

    // ----- Treatments being tested: ClinicalTrials.gov phase 3 and 4 studies -----

    /** Medicines most often tested in phase 3–4 trials for a condition, with the number of trials. */
    fun testedTreatments(condition: String): List<Tally>? {
        val url = "https://clinicaltrials.gov/api/v2/studies?query.cond=${enc(condition.trim())}" +
            "&filter.advanced=${enc("AREA[Phase](PHASE3 OR PHASE4)")}" +
            "&fields=${enc("NCTId,InterventionName,InterventionType")}&pageSize=200"
        val root = get(url) ?: return null
        val counts = HashMap<String, Int>()
        val shown = HashMap<String, String>()
        root.optJSONArray("studies").objects().forEach { study ->
            study.optJSONObject("protocolSection")?.optJSONObject("armsInterventionsModule")
                ?.optJSONArray("interventions").objects()
                .filter { it.optString("type") in setOf("DRUG", "BIOLOGICAL", "DIETARY_SUPPLEMENT") }
                .map { it.optString("name").trim() }
                .filter { it.isNotBlank() && !it.lowercase().contains("placebo") }
                .distinctBy { it.lowercase() }
                .forEach { n ->
                    val key = n.lowercase()
                    counts[key] = (counts[key] ?: 0) + 1
                    shown.putIfAbsent(key, n)
                }
        }
        return counts.entries.sortedByDescending { it.value }.take(20).map { Tally(shown[it.key] ?: it.key, it.value) }
    }
}
