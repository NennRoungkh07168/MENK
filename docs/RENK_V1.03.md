# RENK v1.03 — treatments, side effects, long-term use, more data sources

## New Treatment tab (every search)
- Overview in plain language — MedlinePlus (US National Library of Medicine)
- For a medicine: what it treats and how it works
  - approved uses from the official US label
  - uses worldwide by highest stage reached (approved, phase 3, phase 2) — ChEMBL (EMBL-EBI)
  - "may treat / may prevent" — MED-RT via RxClass (NLM)
  - mechanism of action, first approval year, WHO ATC code
- For a condition: medicines used for it
  - approved or in trials worldwide, grouped by phase — ChEMBL
  - "may treat" — MED-RT (NLM)
  - named in approved uses on US labels — openFDA
  - tap any medicine to open its own page; Back returns to the condition
- Treatments tested in phase 3–4 trials — ClinicalTrials.gov (up to 200 studies)
- Treatment guidelines — Europe PMC publications tagged as guidelines
- Long-term use (also in the Medicine tab): boxed warning, monitoring and tests,
  dependence and stopping, older adults, children, overdose (US label), plus research
  on long-term use and safety (Europe PMC)

## Side effects (Medicine tab)
- Boxed warning shown first
- How serious the FDA reports were: serious, hospital stay, death (with caveats)

## Data sources page (Evidence → Data sources)
Lists all 11 sources, what each provides, where it appears in the app, and coverage.

## PDF and offline
- PDF reports now include the Treatment and long-term sections
- The offline research pack now also stores the Treatment tab for every topic
  (a free openFDA key is now strongly recommended for building the pack — see RENK_V1.01.md)

## Checked before release
The data code and the pack builder were compiled with Kotlin 2.0.21 (no errors).
The screens were checked for syntax and for every RENK name and data field.
A full Android build still happens on GitHub.
