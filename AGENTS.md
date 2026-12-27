# AGENTS.md — QRevy

## Mission
Maintain and extend QRevy, an offline Android/browser/iOS-oriented tool for recovering damaged QR codes while preserving explainability, reproducibility, and user control.

## Repository layout
- `androidApp/`: Android application, CameraX UI, ZXing adapter, session persistence, Android-specific tests.
- `shared/`: Kotlin Multiplatform recovery primitives. `commonMain` must stay free of Android APIs, JVM-only APIs, and ZXing.
- `webApp/`: Independent TeaVM browser app, browser adapters, static assets, and browser tests. Uses the repository Gradle Wrapper and the source/test allowlists in `webApp/shared-sources.txt` and `webApp/shared-tests.txt`.
- `iosApp/`: iOS handoff/bootstrap material. A real SwiftUI Xcode project is intentionally a later milestone.
- `.github/workflows/`: pinned-SHA CI for Android and KMP artifacts.
- `scripts/`: publication, wrapper, and dependency-audit checks.

## Non-negotiable correctness rules
- Never treat Reed-Solomon success alone as proof that recovery is correct.
- Preserve provenance for inferred or repaired modules.
- Preserve manual `0 / 1 / ?` edits and hard FIXED constraints.
- Fixed cells are protected constraints unless the user explicitly permits conflicting recovery candidates. Explicit ECC/mask selections and the selected version/logical orientation remain enforced separately.
- Keep one-finder recovery attempts available even when additional finder-like candidates exist.
- Do not silently reduce validation of QRR session files, backup restrictions, or source-image integrity.
- Confidence scores are explanatory heuristics, not statistical probabilities.

## Shared-core boundary
Code in `shared/src/commonMain` must not import:
- `android.*`
- `java.*` / `javax.*`
- `com.google.zxing.*`
- Apple platform frameworks directly

If shared logic needs a platform service, define a small common interface and implement it outside `commonMain`.

Current shared components include:
- QR matrix and geometry types
- luminance image representation
- finder detection
- homography / geometry fitting
- GF(256) Reed-Solomon errors+erasures
- partial-codeword search
- payload-structure constraint propagation

ZXing-backed QR version/format/block interleave and final payload decode remain in `androidApp` until replaced with common implementations.

## Browser integration
- Keep Sites settings, deployment helpers, and preview-site documents out of this repository.
- Compile shared recovery sources in place; avoid introducing additional copies.
- The four browser variants in `webApp/src/main/kotlin/overrides` are checked against their originals before compilation. Preserve their charset and memory-budget adaptations when synchronizing changes.
- After changing reused Android UI text, regenerate browser labels with `cd webApp && python3 -B scripts/extract-ui-strings.py` and review the generated file.
- Behavior changes to files listed in the browser source/test allowlists, the four browser-variant originals, and the shared Java decoder directory require full validation, including otherwise app-scoped presenters and session codecs. Apply the documentation/comment exception below when executable behavior is unchanged.
- Install Playwright browsers once with `cd webApp && npm ci --ignore-scripts && npx playwright install --with-deps webkit chromium firefox`. Browser tests manage their own server on port 4175 (`QREVY_TEST_PORT` overrides it).
- `scripts/check-web.sh`, `npm run build:engine`, `npm run build`, and `npm run test:browser` share one lock per checkout. `scripts/check-web.sh` holds it from dependency installation through result publication, and nested calls inside it run under that lock. While one holds the lock, another in the same checkout stops before changing files; do not run `npm ci` there by hand meanwhile. Separate worktrees run independently but need distinct `QREVY_TEST_PORT` values.
- PWA sessions use browser storage. Android backup restrictions remain enforced in the Android app; browser privacy documentation describes its separate storage guarantees.

## Required checks before completing a code change
Choose checks by the semantic impact of the complete change set, including callers and shared test fixtures. The following exceptions take precedence over path-based classifications and the final-validation command below:

- For prose-only documentation changes, including bundled PWA guides, privacy/license documents, and notices, check whitespace, content, links, and paired translations. Do not run engine builds, Android checks, or the complete browser suite solely because the document is bundled. If links or packaging change, add only the relevant link, packaging, or rendering checks.
- For source-comment-only changes, review the diff and whitespace. Do not rebuild or rerun runtime tests when executable code is unchanged. This exception excludes annotations, compiler/tool directives, generated inputs, and comments consumed by tools.
- After a successful validation of the implementation, subsequent documentation/comment-only edits do not require repeating that validation, even if the validated implementation is still uncommitted or appears in the branch diff. Record the earlier successful run and review the subsequent delta. If that delta or the earlier coverage cannot be established, investigate before choosing checks.
- For changes to this file alone, check whitespace and consistency with the validation policy and scripts. Run script regression tests only when script behavior or its tests change.
- The change-check script is a conservative path-based selector. Inspect its dry-run output; when it over-selects solely for the exceptions above, run the relevant checks directly and explain the scope. Do not modify files or test receipts to manufacture cache reuse.

For changes outside those exceptions, use the change-check script for local validation (Python 3.10+):

```bash
python3 -B scripts/check-changes.py --dry-run
python3 -B scripts/check-changes.py
```

By default, this includes staged, unstaged, and untracked changes relative to `HEAD`. To validate committed work, supply `--base <ref>`; it includes commits since the merge base with that ref and all local edits. A clean working tree without `--base` does not validate the latest commit. Inspect the printed paths, scope, and reasons before relying on a reduced run.

| Changed area | Required local checks |
| --- | --- |
| Prose-only documentation or ordinary source comments, in any directory | Apply the documentation/comment exceptions above |
| Android application/UI/session Kotlin or display resources, including their UI/session tests, excluding browser-shared paths | All Android unit tests except the two exhaustive geometry studies, lint, and debug build |
| Android-only recovery Kotlin, core tests, test resources, manifest/XML rules, or app build/ProGuard configuration | All Android unit tests including both exhaustive geometry studies, lint, and debug build; no browser checks |
| This file (`AGENTS.md`) only, optionally with documentation | Whitespace checks; review consistency with the validation scripts; script regression tests only if scripts or their tests change |
| PWA-only sources, assets, tests, scripts, vendored ZXing, app build/npm/Playwright configuration, or document packaging/rendering behavior | `scripts/check-web.sh`: browser JVM tests, engine generation, static build, Node tests, and all Playwright projects; no Android checks |
| Shared test sources or fixtures only, excluding browser-shared paths | Shared JVM tests |
| Shared production code, browser-shared paths, browser source/test allowlists, repository-wide build/dependency/CI configuration, validation scripts, or unclassified executable files | Full checks |

After applying the documentation/comment exceptions, mixed changes combine the required checks; any remaining full-check path makes the entire run full. The app scope retains session compatibility, source-image integrity, manual-edit, and ordinary geometry tests, including 48 default-width recovery cases. It excludes only the exhaustive displacement sweep and expanded width/rotation study. Use `--full` whenever the semantic impact exceeds the path classification. New source areas require full checks until their dependencies are reviewed.

Platform ownership follows dependencies, not just directory names. Browser-shared inputs include `webApp/shared-sources.txt` and `webApp/shared-tests.txt` entries, the Android originals checked by `webApp/scripts/check-source-overrides.mjs`, and `androidApp/src/main/java/com/google/zxing/qrcode/decoder/`. Changes to these inputs validate both platforms. Android-only changes that regenerate browser labels also require browser checks through the generated file. PWA-only build settings belong to the independent `webApp` Gradle build; root build settings and validation selectors still require full checks.

For intermediate feedback, `python3 -B scripts/check-changes.py --quick` runs the development checks even on a clean tree, omitting only the expanded width/rotation study. It keeps the displacement sweep, the 48 default-width cases, and all other checks. It cannot be combined with `--full` and does not satisfy final validation.

Before handing off an implementation change that has not already passed the required validation, run final validation without `--quick` against the branch the change will merge into, usually `main`. The documentation/comment exceptions above still apply:

```bash
python3 -B scripts/check-changes.py --base main
```

This selects checks from every commit since the merge base plus all local edits, and it reuses unchanged work: Gradle skips up-to-date tasks, and browser tests reuse a matching successful run under the rules below. After a successful `--quick` run with no further edits, the full-scope Android unit tests are the main remaining cost. Do not force reruns with `--full` or Gradle `--rerun-tasks` only to repeat checks; `--full` always reruns every browser test. Independent validation stages continue after a test-stage failure and report all failed stages; prerequisite failures still stop immediately.

Full development validation is:

```bash
python3 -B scripts/check-changes.py --full
```

This runs wrapper/bootstrap verification, the shared boundary check, script regression tests, `scripts/check-web.sh` (browser JVM tests, TeaVM generation, static build, Node tests, and all Playwright projects), `:shared:jvmTest`, all `:androidApp:testDebugUnitTest` tests, `:androidApp:lint`, and `:androidApp:assembleDebug`. Full runs on macOS also build `:shared:assembleXCFramework`. Existing Android CI and extended recovery fuzz runs always use full test coverage.

Local browser validation reuse:
- On Debian-family Linux, a complete successful browser run is reused for 24 hours when built assets, tests, tooling, installed browsers, host package state, WSL-provided graphics components, the kernel, and the execution environment match. Outside WSL, the boot must also match; under WSL, rebooting alone does not prevent reuse. Other checks still run.
- The environment match covers only variables that can affect browser execution, such as QRevy test settings, Playwright, Node, and npm configuration, tool and browser paths, locale, time zone, fonts, native libraries, graphics, browser engines, and proxies; terminal, shell, and agent session variables do not prevent reuse.
- `--full`, CI, filtered browser commands, direct `npm run test:browser`, and custom browser/font/library overrides always execute browser tests. Set `QREVY_BROWSER_CACHE=refresh` to rerun and refresh the receipt, or `QREVY_BROWSER_CACHE=off` to disable reuse.
- `QREVY_BROWSER_CACHE=resume` reuses completed project/spec-file units from the same inputs within 24 hours. It is diagnostic: failure history is retained, and a fresh successful complete run is required before validation passes. Editing inputs starts a new campaign. To investigate a failure, run the affected specs and projects with a filtered `npm run test:browser` command, then run one complete validation.
- Temporary exception for WebKit bug 325840: under load, WebKit can cancel the first navigation to the COOP-protected app, so `page.goto` never completes and a longer timeout cannot help. When a complete run fails only with at most three WebKit `page.goto` timeouts waiting for `load`, each of those tests is rerun once, individually, and the run passes only if every rerun passes. Retried tests are reported and listed in the receipt. Any other failure keeps the run failed. In CI, where each Playwright project runs in its own job, the limit is one such timeout per WebKit project. Remove this exception once a Playwright release ships the WebKit fix.
- Unexplained skips, missing results, other retries, and global errors do not certify units. Partial receipts are published only after the test process exits, so a hard kill before report completion cannot checkpoint that invocation. The checkout lock is released only after every supervised process has exited.
- Timing reports alongside browser JSON reports record per-project navigation/action p95 and maximum durations. Test, navigation, action, assertion, and server budgets can be configured independently with `QREVY_TEST_TIMEOUT_MS`, `QREVY_NAVIGATION_TIMEOUT_MS`, `QREVY_ACTION_TIMEOUT_MS`, `QREVY_EXPECT_TIMEOUT_MS`, and `QREVY_SERVER_TIMEOUT_MS`; the total test budget still bounds its actions. Do not shorten budgets or add retries without timing evidence.
- Prose-only edits to bundled PWA privacy and license documents use the documentation checks above. Changes to their loading, rendering, packaging, or access controls require the relevant browser checks.

For release-affecting changes, run full development validation and also:

```bash
./gradlew :androidApp:assembleRelease :androidApp:bundleRelease
./scripts/check-publication-readiness.sh
./scripts/release-audit.sh
```

The release audit always uses full test coverage. Do not use the reduced app scope to replace release validation.

## CI rules
- The browser workflow builds the app once with `scripts/check-web.sh --build-only`, then runs `webApp/scripts/check-browser.mjs --project=<name>` in a separate job for every project in `webApp/playwright.config.js`. Local full validation still runs everything in one command.
- Keep third-party GitHub Actions pinned to full 40-character commit SHAs.
- Do not add unverified wrapper binaries.
- Do not add release-signing secrets to source or Codex instructions.
- Android CI must continue producing a debug APK artifact.
- KMP CI must continue producing `QRRepairCore.xcframework` on macOS.

## Privacy / security
- The app is offline by default. Do not add `INTERNET` permission without explicit approval and a privacy review.
- Repair sessions belong in Android `noBackupFilesDir`.
- Camera temporary files must be deleted after import and purged on startup.
- Do not store user-attached images in the repository, including copies, crops, resized or converted derivatives, or encoded/embedded image data.
- Do not commit user-specific attachment filenames or local filesystem paths. External-image diagnostics must be explicitly opt-in and receive their path at runtime.
- Regression tests derived from user-attached images must use independently generated synthetic fixtures, not the original image data.
- URLs recovered from QR payloads must never open automatically.
- Display and compare recovered text without masking or redacting its contents; copying must preserve the complete recovered text.

## Licensing
- Preserve `LICENSE`, `NOTICE.md`, `THIRD_PARTY_NOTICES.md`, `PRIVACY.md`, and `SECURITY.md`.
- Do not copy prose, images, or code from Robert Xiao's article. The recovery technique may be independently implemented and cited as inspiration.
- Re-run dependency/license review after changing dependencies.

## Language policy
- English is the default language for repository content, including documentation, code comments, identifiers, commit messages, pull requests, tags, and release notes.
- Japanese is allowed in documentation only in files whose names end in `.ja.md`.
- `README.md` is the default English README; `README.ja.md` is its Japanese counterpart.
- Product localization resources, user-facing Japanese strings, and tests that verify Japanese localization are exempt from the English-only rule.
- Keep paired English and Japanese documentation aligned when behavior or user guidance changes.

## Documentation and test scope
- Describe current behavior and UI, not the sequence of past implementation changes. Remove obsolete transition notes and redundant interaction details when updating guidance.
- Use product terminology in documentation rather than internal enum names or implementation identifiers.
- Name and structure tests around current observable behavior and supported guarantees. Keep compatibility and validation tests for formats and inputs the application still supports; remove obsolete UI assumptions rather than preserving change history in tests.
- Keep release history in release notes instead of embedding it in current usage guidance.

## Publication blockers
The permanent package/namespace is `io.github.earthdiver.qrrepair`. Do not invent signing credentials, store identifiers, or a public privacy-policy URL; those values must be supplied by a project maintainer before store release.

## Collaboration and maintainer signing
- Questions, requests for explanations, and diagnostic inquiries authorize investigation and answers only. Do not modify code, tests, documentation, or settings unless the user explicitly instructs or requests a change; do not interpret a suspected bug or a question about behavior as permission to fix it.
- If a user instruction is ambiguous, ask the user to clarify it before proceeding instead of silently choosing an assumption.
- Commits and tags created on behalf of a project maintainer must use cryptographic signatures (`git commit -S` and `git tag -s`). This does not impose a signing requirement on external contributors unless the repository contribution policy says otherwise.
- Before creating the first signed commit or tag in a working session, if the signing-key passphrase is not already cached, ask the maintainer to unlock the key and prime the passphrase cache in their own terminal. Never ask anyone to disclose a passphrase or store signing credentials, key identifiers, or private publication details in the repository or its instructions.

## Preferred change style
- Small, reviewable commits/PRs.
- Add regression tests for every bug fix.
- Avoid broad rewrites of recovery math unless a failing test demonstrates the need.
- Keep Android behavior unchanged while extracting code to `shared`.
