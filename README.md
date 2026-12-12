# FitnessAnalyzer

[中文文档](README_CN.md)

> **Version 3.5.0 — Beta (invitation only)** · Windows 10/11 x64 · Local-first desktop application  
> **Development status:** an incomplete, work-in-progress build; further upgrades are planned.  
> **Proprietary software. Not open source.** Source access is provided solely for evaluation, audit, and reproducible build verification.

FitnessAnalyzer is a Windows desktop application for planning, recording, and analysing resistance-training and nutrition data. The primary dataset is stored in a local SQLite database, and all core workflows remain available without a network connection. Optional account sign-in, client-side encrypted cloud backup, and controlled cross-device synchronization are disabled by default and require explicit enablement.

## Product status

| Item | Current state |
|------|---------------|
| Release channel | 3.5.0 Beta, invitation only |
| Supported platform | Windows 10/11 x64 desktop |
| Distribution | MSI installer, portable ZIP, executable Fat JAR, source archive |
| Core availability | Fully offline by default; no telemetry |
| Optional services | Account sign-in, encrypted cloud backup, controlled Beta sync — off by default |
| Packaging note | Beta installers are not code-signed; SmartScreen may display a warning |

## Core capabilities

### Training

- Create and edit training plans with per-set weight, repetitions, RPE/RIR, rest, warm-up and failure flags; create from templates and publish immutable plan versions.
- Schedule workouts by date; calendar distinguishes planned sessions from completed ones. Weekly cycle plans can generate 4/8/12-week schedules with conflict preview before commit.
- Live workout mode records each set on Enter, starts rest automatically, advances to the next set, validates input in place, and restores draft sessions.
- Stable exercise catalogue with 1,154 built-in exercises, aliases, tracking types, and many-to-many muscle-group mapping; exercise guides for 36 core movements.
- Training history, personal-record detection, repeat-last-session workflow, recycle bin, and soft-delete recovery.

### Nutrition

- Meal and food logging with calories and macronutrients, favourite foods, inline quick entry, and undo after deletion.
- Date- and meal-based nutrition scheduling with one-click "mark as consumed".
- Daily totals and seven-day trends.

### Progress and analytics

- Body-metric cards for weight, body-fat, and circumferences, showing current value, distance to goal, and change since the previous entry; a 30-entry weight trend chart.
- Progress photos, body-composition trends, estimated 1RM, and load progression.
- Acute:chronic workload ratio (7-day acute / 28-day chronic), muscle-recovery heat map, and structured training reports with selectable sections and export to Markdown.

### Coaching

- Rule-based weekly summaries that require no external API.
- Explanable training recommendations with conclusion, rationale, evidence, confidence tier, and algorithm version. Applying a recommendation requires explicit confirmation and is written transactionally; rejection leaves training data unchanged.
- Adaptive goal management with numeric targets, units, ranges, minimum meaningful change, and achievement state. Strength goals use same-exercise e1RM and prescription attainment rather than total training volume. Constrained policies enforce change ceilings, confidence requirements, guardrails, and cooldown periods.
- Optional AI analysis through any user-supplied OpenAI-compatible endpoint. Multiple conversations, data references, and image-based meal estimation are supported. AI may write future schedule entries only; it cannot modify existing plans. Without configured credentials, no network request is made.

### Privacy and optional cloud

- Local backups and imports support CSV, Strong, and Hevy formats.
- Encrypted cloud backup uses a workspace-specific wrapping key and data encryption key, AES-256-GCM chunk encryption, and a recovery credential independent of the account password. Restore creates a new workspace by default; overwrite requires confirmation, a pre-restore backup, and a controlled restart.
- Controlled Beta sync publishes desktop schedules to a PWA companion. The companion records sessions offline with stable UUIDs, schedule provenance, prescription revision, and set-level evidence; a transactional outbox synchronizes on reconnection while preserving conflicting records on both sides. Sync is disabled by default (`FA_SYNC_ENABLED=false`) and limited to authorised test accounts.

## Architecture

Layering: `app → ui → application → service → storage → model`. `domain` and `intelligence` contain pure domain models and computation; `util` provides cross-cutting infrastructure.

| Directory | Responsibility |
|-----------|----------------|
| `src/app` | JavaFX entry point, launcher, single-instance guard, application assembly |
| `src/ui` | Main shell, pages, dialogs, charts, themes, and internationalisation |
| `src/application` | Transactional training services, plan versions, cycles, proposal confirmation and audit |
| `src/service` | Scoring, fatigue, progression, risk, intensity, reports, AI, backup and import |
| `src/domain`, `src/intelligence` | Stable identifiers, metric envelopes, volume/e1RM/PR, dose, frequency, progression decisions |
| `src/storage` | SQLite persistence, migration runner, and repositories |
| `src/model` | Training plans, sessions, records, sets, body metrics, and nutrition models |
| `src/util` | Paths, logging, i18n, units, themes, fonts, export, and HTML conversion |
| `test` | JUnit 5 suite, including JavaFX smoke and migration tests |

## Requirements

| Item | Requirement |
|------|-------------|
| Operating system | Windows 10 or 11 |
| JDK | 22 |
| JavaFX | 21 SDK, extracted to `lib/javafx-sdk-21/` (not committed) |
| Build tool | Maven 3.6 or newer |
| Optional packaging | Full JDK and write permission; WiX Toolset for MSI generation |

## Build and run

```powershell
$env:JAVA_HOME = '<JDK22_HOME>'
$env:MAVEN_OPTS = '-Duser.language=en -Duser.country=US'

# Add -s <settings.xml> if a custom Maven configuration is required.
mvn -B clean package

# Launch the application; --console keeps startup logs visible.
.\start-fa.bat --console
```

The build produces `target/FitnessAnalyzer-3.5.0.jar`. To launch the Fat JAR directly:

```powershell
java --module-path lib\javafx-sdk-21\lib `
     --add-modules javafx.controls,javafx.fxml,javafx.web,javafx.graphics,javafx.base `
     -jar target\FitnessAnalyzer-3.5.0.jar
```

To produce a double-clickable Windows executable, run `build-exe.bat`. The output is placed in `dist/FitnessAnalyzer/FitnessAnalyzer.exe`.

## Data storage and privacy

| Content | Location |
|---------|----------|
| Data directory | `%APPDATA%\FitnessAnalyzer` |
| Override | `-Dfitnessanalyzer.dataDir=<directory>` or `FITNESSANALYZER_DATA_DIR` |
| Database | `<data>\fitness_analyzer.db` (SQLite, WAL, `PRAGMA user_version` migrations) |
| Logs | `<data>\logs\app.log` |
| Preferences and credentials | `<data>\app_prefs.properties`, `<data>\ai_credential.dat` (AES-GCM encrypted) |
| Backups | `<data>\backup\*.zip` and database snapshots (seven retained) |
| Report archive | `<data>\reports\<plan>\*.md` |

No runtime data is stored in the repository. Legacy data found in the working directory is copied into the data directory at startup, and the original files are renamed with a `.migrated` suffix.

## Quality assurance

- JUnit 5 suite under `test/`; the last recorded run contained 1,301 test cases with 6 conditionally skipped.
- JaCoCo line-coverage gate of 34% is enforced during packaging; reports are written to `target/site/jacoco/index.html`.
- UI audit script `scripts/ui/Run-UiAudit.ps1` checks text truncation and contrast across four themes and both languages in a real JavaFX toolkit.
- Data-layer tests use temporary SQLite databases; UI smoke tests construct real JavaFX scenes and skip automatically when no display is available.

## Documentation

- `README_CN.md` — Chinese user and developer overview
- `AGENT.md` — engineering conventions for agents and new contributors
- `BUILD_INSTRUCTIONS.md` — detailed build instructions and troubleshooting
- `提升清单.md` — roadmap and delivery progress
- `docs/` — design specifications, acceptance reports, release gates, and verification evidence
- `website/` — public website assets and release metadata

## License

FitnessAnalyzer is **proprietary software and is not open source**. The source code is published for limited evaluation, audit, and reproducible build verification only. No licence to copy, modify, fork, distribute, or create derivative works is granted. See [`LICENSE`](LICENSE) for the full notice.
