# CopyCat
Android chess replicas · Kotlin + Jetpack Compose.

## Iteration 1 — interface foundation
- Dark/lime design, cream/black pawn icon, animated navigation and overlay menus.
- Five locally saved replica profiles, creation, duplicate prevention and confirmed deletion.
- 20–500 requested games, four time controls, color selection, player name and 100–3200 Elo, gallery avatar.
- Immersive mode and display-cutout padding.

## Iteration 2 — local practice
- Chesslib 1.3.7 for legal move generation, special moves and terminal positions.
- Tap and drag, legal target dots/rings, last move, pulsing check, adaptive animations, queued premoves and promotion picker.
- Monotonic clocks, timeout/resignation, PGN copy and local game history.
- Four original synthesized move sounds. Piece rendering uses Android chess glyphs; exact external artwork is not bundled yet.
- Temporary legal-move practice opponent, NOT a personalized replica. No estimated rating is shown.
- Five JVM test cases; Android device behavior and 60 FPS still require testing.

## Iteration 3 — archive and engine integration
- Public Chess.com monthly archive import (20–500 requested recent games), standard chess, exact 1+0, 3+0, 5+0, 10+0 only.
- WorkManager background task, progress, cancel/retry, atomic local profile persistence.
- Recency weighting, opening position frequencies, move-type preferences and PGN clock sample distributions separated by control.
- Local Maia-3 5M ONNX adapter with SHA-256 checked model download, legal move masking and statistical fallback. Native inference has not yet been validated against the browser reference.
- Profile rating currently reflects recent historical Chess.com ratings, NOT calibrated playing strength.
- See iteration 4 for the subsequent implementation; calibrated Elo remains pending. A statistical fallback is explicitly labeled; it is not an accurate player clone.

## Iteration 4 — replica behavior and validation
- Maia detects ONNX rating tensor types. Iteration 5 replaced the unverified numerical reference check with a runtime compatibility smoke test; numerical parity with the original model remains to be demonstrated.
- Opening frequencies, opportunity-normalized move preferences, material-based endgame categories, clock-aware timing and speculative legal bot premoves.
- Hold out newest games per control to compare Maia's top move with personalized ranking. After measurement, include those games in the final profile. Measurements are position prediction rates, not Elo or a guarantee of style fidelity.
- Optional Stockfish 18 UCI evaluation of sampled recent positions with bounded node counts; per-phase error distributions influence experimental policy temperature.
- Stockfish ARM64 packaging in CI; Android 10+ required. Stockfish source and GPLv3: https://github.com/official-stockfish/Stockfish/tree/sf_18 ; original binary/source archive: https://github.com/official-stockfish/Stockfish/releases/tag/sf_18 . Maia-3 model is AGPL-3.0: https://github.com/CSSLab/maia3 . Distribution licensing and complete corresponding source notices must be reviewed before release.
- Historic Chess.com ratings are labeled as such. Calibrated playing-strength Elo and actual device performance are still unverified.

## Iteration 5 — polish and stability
- Three board palettes (Classic, Icy Sea, Olive), two optional licensed sets (Chessnut and Cburnett), cached bitmap rendering and glyph fallback.
- Build script prepares artwork and preserves SVG source and attribution. Original Alpha assets are not bundled because of redistribution restrictions.
- Persisted appearance settings, local opponent avatar cache, deletion cleanup and less frequent profile decoding.
- WorkManager foreground analysis notification, subject to Android foreground restrictions.
- Corrected premove minimum clock charge, clock tags in exported PGN, and two regression tests.
- Maia runtime smoke check verifies legal normalized probabilities but does not prove numerical parity or personalization quality.

## Iteration 6 — final planned implementation (0.6.0)
- Historical Maia 5M encoding checked against the upstream reference generator; channel 96 is kept zero. Eight published numeric policy fixtures run before native play. See https://mobilemaia.org/lab/inference/fixtures-5m.json and https://github.com/Dash1971/mobilemaia.org/blob/main/tools/make_5m_reference.py .
- Personal policy uses a normalized mixture of opening evidence and Maia, with shrinkage for sparse data. Held-out predictions use the same distribution and the historical opponent rating.
- Reduced repeated phase calculations; recent error sampling and explicit engine failures; estimated analysis duration from actual prior jobs rather than invented timings.
- Two more JVM regression tests. Board bitmap producer corrected for lint.
- v0.5 build/test/artwork and APK artifact confirmed in Actions run 47228135494; lint failed separately. v0.6 must pass its own CI and Android-device acceptance tests.

## Remaining acceptance checks
Install and run on ARM64 Android, import a real player, verify Maia reference checks, Stockfish execution, endgame behavior, clock estimates, actual similarity and performance. Historical Chess.com Elo is not a calibrated bot playing-strength estimate; the requested 1–10 similarity scale is not scientifically calibrated and is not fabricated. This is a preview, not a fully validated release.

## Build
JDK 17, Gradle 8.9, Android SDK 35: `gradle :app:testDebugUnitTest :app:assembleDebug :app:lintDebug`.
GitHub Actions provides a debug APK artifact when the build succeeds.

## Remaining iterations

Chesslib: https://github.com/bhlangonijr/chesslib (Apache-2.0).
Exact artwork, audio quality, complete edge-case coverage and device performance are not yet verified.

## 0.7.0 — replica quality iteration 1 of 2
- Recorded opening moves take priority, with recent-game weighting and cross-control opening evidence when local evidence is missing.
- Offline Stockfish candidate scores constrain Maia/style choices using sampled recent centipawn losses. If native engines are unavailable, a two-ply local tactical evaluator replaces random play.
- Expanded Stockfish sample ceiling from 96 to 320 positions per control and up to 30 recent games per control; actual counts depend on data and engine availability.
- Timing is sampled from matching clock/phase bands without borrowing long delays from unrelated time bands. Recent ratings are represented by the median of the 15 latest valid games in the selected control, not a calibrated replica Elo.
- Old profiles must be refreshed (schema 2). Four additional JVM regression tests cover openings, fallback tactics, shared opening evidence and time bands.
- Still pending: confirmed CI for this version, actual Android engine and timing performance, independent prediction calibration and measured playing strength. No numeric similarity guarantee is made.

## 0.8.0 — replica quality iteration 2 of 2
- Learn context-specific error magnitude from sampled Stockfish positions: opening/middlegame/endgame, advantage, clock pressure. Ceiling 420 positions per control; the actual count depends on archive and engine availability. Rare pawn and elementary mating endgames receive extra sampling.
- Learn off-book development preferences with legal-move opportunity counts. Use observed opening-position timing when there is sufficient evidence.
- Target strength is a regularized performance estimate from up to 60 recent rated results and opponent ratings per control, anchored to recent Chess.com rating. With fewer than 12 rated results, use the recent rating. This is not independently measured replica Elo.
- Bound Stockfish live searches by the sampled thinking-time budget, recover from search timeouts, and distinguish faster mating scores. Restrict speculative recapture premoves to actual captures.
- Replace problematic bitmap produceState call with explicit state and LaunchedEffect. Add two JVM regression tests. Schema 3 requires refreshing profiles.
- v0.7 compilation, tests and standalone release publication succeeded in run 47303847320; lint failed. v0.8 still requires CI and real-device acceptance. The held-out metric is a move-ranking diagnostic, not proof of full hybrid playing strength or style fidelity.

## 0.9.0 — Deep analysis and board annotations
- Preserve full empirical error magnitudes, including rare large errors; candidate selection is no longer restricted to the strongest moves. Mixed tactical/Stockfish evaluations are approximate and require real play testing.
- Optional Deep mode for creation and refresh: up to 100 recent games and 1200 scored positions per control, compared to 30 and 420 normally; search node ceiling 14000 vs 5500. Schema 4 requires profile refresh.
- Display bot-scale estimate separately from the human rating used for conditioning. The local heuristic is anchored to the requested example 400 -> 1100; there is no validated official conversion or independently measured bot rating.
- Highlight the drag destination. Hold one finger on the board and tap another square with a second finger to toggle red marks, or drag that second finger to preview and commit an arrow. Normal board interaction clears annotations.
- Two new JVM regression tests; actual multitouch behavior, profile quality and device performance remain to be verified.
