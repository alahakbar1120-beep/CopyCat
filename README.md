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

## Build
JDK 17, Gradle 8.9, Android SDK 35: `gradle :app:testDebugUnitTest :app:assembleDebug :app:lintDebug`.
GitHub Actions provides a debug APK artifact when the build succeeds.

## Remaining iterations
6. Similarity improvements, analysis performance and final fixes.

Chesslib: https://github.com/bhlangonijr/chesslib (Apache-2.0).
Exact artwork, audio quality, complete edge-case coverage and device performance are not yet verified.
