package org.mekn.app

import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Evidence tab: the saved-PDF library (offline) and the guide to evidence levels. */
@Composable
fun EvidenceScreen() {
    var tab by rememberSaveable { mutableStateOf(0) }
    var viewing by remember { mutableStateOf<File?>(null) }

    BackHandler(enabled = viewing != null) { viewing = null }

    val open = viewing
    if (open != null) {
        PdfViewer(open, onBack = { viewing = null })
        return
    }

    Column(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxWidth().background(Mekn.Ink).statusBarsPadding(), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = MAX_WIDTH).fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("Evidence", color = Mekn.Ground, fontFamily = Mekn.Display, fontWeight = FontWeight.SemiBold, fontSize = 26.sp)
                Text("Saved PDF reports, how evidence is graded, and where the data comes from",
                    color = Mekn.OnInkMuted, fontSize = 12.sp)
                Segmented(listOf("Saved PDFs", "How we grade", "Data sources"), tab, { tab = it })
            }
        }
        when (tab) {
            0 -> SavedPdfList(onOpen = { viewing = it })
            1 -> EvidenceGuide()
            else -> DataSourcesList()
        }
    }
}

@Composable
private fun SavedPdfList(onOpen: (File) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var refresh by remember { mutableStateOf(0) }
    val files = remember(refresh) { PdfExport.savedReports(context) }
    var pendingExport by remember { mutableStateOf<File?>(null) }
    var confirmDelete by remember { mutableStateOf<File?>(null) }

    // "Save a copy": the user picks a place such as Downloads, to share or keep outside the app.
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        val f = pendingExport
        if (uri != null && f != null) {
            scope.launch {
                val ok = withContext(Dispatchers.IO) { PdfExport.exportCopy(context, f, uri) }
                Toast.makeText(context, if (ok) "Copy saved" else "Couldn't save the copy", Toast.LENGTH_SHORT).show()
            }
        }
        pendingExport = null
    }

    confirmDelete?.let { f ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Delete this report?") },
            text = { Text(f.name) },
            confirmButton = {
                TextButton(onClick = { f.delete(); confirmDelete = null; refresh++ }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Cancel") } }
        )
    }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            Modifier.widthIn(max = MAX_WIDTH).fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (files.isEmpty()) {
                item {
                    BorderCard {
                        Text("No saved reports yet", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = Mekn.Ink)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "Search any medicine, disease or herb, or open a library page, then tap the PDF button at the " +
                                "top right. The report is saved here and opens without internet.",
                            fontSize = 14.sp, lineHeight = 20.sp, color = Color(0xFF2F3A4A)
                        )
                    }
                }
            } else {
                item {
                    Text("${files.size} saved reports · stored on this device", fontSize = 13.sp, color = Mekn.Muted)
                }
            }
            items(files, key = { it.name }) { f ->
                Surface(
                    color = Mekn.Surface, shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, Mekn.Line), modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Outlined.PictureAsPdf, contentDescription = null, tint = Mekn.Preclinical)
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(f.name.removeSuffix(".pdf"), fontWeight = FontWeight.SemiBold, color = Mekn.Ink)
                                val date = SimpleDateFormat("d MMM yyyy, HH:mm", Locale.getDefault()).format(Date(f.lastModified()))
                                Text("$date · ${(f.length() / 1024).coerceAtLeast(1)} KB", fontSize = 12.sp, color = Mekn.Muted)
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(onClick = { onOpen(f) }) { Text("Open") }
                            TextButton(onClick = { pendingExport = f; exporter.launch(f.name) }) { Text("Save a copy") }
                            TextButton(onClick = { confirmDelete = f }) { Text("Delete", color = Mekn.Preclinical) }
                        }
                    }
                }
            }
        }
    }
}

/** Shows a saved PDF inside the app, page by page, with Android's built-in PdfRenderer. */
@Composable
private fun PdfViewer(file: File, onBack: () -> Unit) {
    val pages by produceState<List<ImageBitmap>?>(initialValue = null, file) {
        value = withContext(Dispatchers.IO) {
            try { renderPdf(file, 1100) } catch (e: Exception) { emptyList() }
        }
    }
    Column(Modifier.fillMaxSize()) {
        PageHeader(file.name.removeSuffix(".pdf"), "Saved report · works offline", onBack)
        Box(Modifier.fillMaxSize().background(Color(0xFFDDD9D0)), contentAlignment = Alignment.TopCenter) {
            val list = pages
            when {
                list == null -> Row(Modifier.padding(24.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(10.dp))
                    Text("Opening report…", color = Mekn.Muted)
                }
                list.isEmpty() -> Text("This report couldn't be opened.", color = Mekn.Preclinical, modifier = Modifier.padding(24.dp))
                else -> LazyColumn(
                    Modifier.widthIn(max = MAX_WIDTH).fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(list.size) { i ->
                        Image(
                            bitmap = list[i], contentDescription = "Page ${i + 1}",
                            contentScale = ContentScale.FillWidth,
                            modifier = Modifier.fillMaxWidth().background(Color.White)
                        )
                    }
                }
            }
        }
    }
}

private fun renderPdf(file: File, widthPx: Int): List<ImageBitmap> {
    val out = mutableListOf<ImageBitmap>()
    val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    val renderer = PdfRenderer(pfd)
    try {
        for (i in 0 until minOf(renderer.pageCount, 40)) {
            val page = renderer.openPage(i)
            try {
                val height = (widthPx.toFloat() * page.height / page.width).toInt()
                val bmp = Bitmap.createBitmap(widthPx, height, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(android.graphics.Color.WHITE)
                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                out += bmp.asImageBitmap()
            } finally {
                page.close()
            }
        }
    } finally {
        renderer.close()
        pfd.close()
    }
    return out
}

// =====================================================================
// Data sources
// =====================================================================

private data class DataSource(
    val name: String, val by: String, val gives: String, val usedIn: String, val coverage: String, val url: String
)

private val SOURCES = listOf(
    DataSource("Europe PMC (includes PubMed)", "EMBL-EBI, Europe, with the US National Library of Medicine",
        "Over 40 million research papers and abstracts, study types, open-access full text, treatment guidelines, long-term safety studies",
        "Summary, Papers, Treatment", "Worldwide", "https://europepmc.org"),
    DataSource("ClinicalTrials.gov", "US National Library of Medicine",
        "Registered clinical studies from many countries: phase, status, participants, countries, posted results and serious adverse events",
        "Trials, Treatment", "Worldwide (registered there)", "https://clinicaltrials.gov"),
    DataSource("ChEMBL", "EMBL-EBI, Europe",
        "Which medicines are approved or in trials for each disease, highest phase reached, mechanism of action, WHO ATC codes",
        "Treatment", "Worldwide (FDA, EMA and other regulators, trial registries)", "https://www.ebi.ac.uk/chembl"),
    DataSource("RxNorm / RxClass with MED-RT", "US National Library of Medicine",
        "Medicines that may treat or prevent each condition, and a medicine's uses",
        "Treatment", "Mainly US terminology", "https://lhncbc.nlm.nih.gov/RxNav"),
    DataSource("MedlinePlus", "US National Library of Medicine",
        "Plain-language overviews of diseases: causes, symptoms, diagnosis and treatment",
        "Treatment", "Written for the public", "https://medlineplus.gov"),
    DataSource("openFDA: drug labels", "US Food and Drug Administration",
        "Approved uses, how it works, dosage and administration, side effects, interactions, contraindications, boxed warnings, " +
            "monitoring, dependence, older adults, children, pregnancy, overdose",
        "Medicine, Treatment", "US labels", "https://open.fda.gov"),
    DataSource("openFDA: FAERS side-effect reports", "US Food and Drug Administration",
        "Millions of side-effect reports from patients, doctors and companies: most-reported effects and how many were serious",
        "Medicine", "Reports from the US and other countries", "https://open.fda.gov"),
    DataSource("openFDA: Drugs@FDA, NDC directory, recalls", "US Food and Drug Administration",
        "Approvals and dates, products and manufacturers on the US market, manufacturing recalls",
        "Medicine", "US", "https://open.fda.gov"),
    DataSource("PubChem", "US National Center for Biotechnology Information",
        "Over 100 million chemical compounds: formula, structure drawing, identifiers, computed properties",
        "Chemistry", "Worldwide", "https://pubchem.ncbi.nlm.nih.gov"),
    DataSource("RENK Library (built in)", "Compiled for RENK from WHO, EMA, FDA, CDSCO, NMPA, national agencies, guidelines and textbooks",
        "Medicines, diseases, herbs, vegetables, extraction, biochemistry, companies, institutes, universities, hospitals, regulators, devices, guides",
        "Explore", "Germany, India, China, Russia, Spain, Cambodia, EU, US, WHO", ""),
    DataSource("RENK offline research pack (built in)", "Built on GitHub from the sources above",
        "Saved results for about 300 topics so they open with no internet",
        "Explore → Offline research pack", "Topics in offline_topics.txt and study_topics.txt", "")
)

@Composable
private fun DataSourcesList() {
    val uri = androidx.compose.ui.platform.LocalUriHandler.current
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            Modifier.widthIn(max = MAX_WIDTH).fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Text("Every result in RENK comes from one of these public sources, and each card names its source. " +
                    "All of them are free to use.", fontSize = 14.sp, lineHeight = 20.sp, color = Color(0xFF2F3A4A))
            }
            items(SOURCES, key = { it.name }) { s ->
                Surface(color = Mekn.Surface, shape = RoundedCornerShape(10.dp), border = BorderStroke(1.dp, Mekn.Line),
                    modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(s.name, fontWeight = FontWeight.Bold, fontSize = 15.sp, color = Mekn.Ink)
                        Text(s.by, fontSize = 12.sp, color = Mekn.Muted)
                        Text(s.gives, fontSize = 14.sp, lineHeight = 20.sp, color = Color(0xFF2F3A4A))
                        Text("Shown in: ${s.usedIn} · Coverage: ${s.coverage}", fontSize = 12.sp, color = Mekn.Muted)
                        if (s.url.isNotBlank()) TextButton(onClick = { uri.openUri(s.url) }) { Text("Open website") }
                    }
                }
            }
            item {
                Text("Not available as open data, so not searched live: EMA, CDSCO (India), NMPA (China) and other national " +
                    "regulators, and the WHO trial portal. Their key facts are in the built-in Library instead.",
                    fontSize = 12.sp, lineHeight = 16.sp, color = Mekn.Muted)
            }
        }
    }
}
