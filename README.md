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
- Stockfish, evaluation-based error/skill modeling, opponent premoves, calibrated Elo and validation remain for the next iteration. A statistical fallback is explicitly labeled; it is not an accurate player clone.

## Build
JDK 17, Gradle 8.9, Android SDK 35: `gradle :app:testDebugUnitTest :app:assembleDebug :app:lintDebug`.
GitHub Actions provides a debug APK artifact when the build succeeds.

## Remaining iterations
4. Personalization, timing, estimated Elo, validation, bot premoves.
5. Integration, stability, APK and UX tests.
6. Similarity improvements, analysis performance and final fixes.

Chesslib: https://github.com/bhlangonijr/chesslib (Apache-2.0).
Exact artwork, audio quality, complete edge-case coverage and device performance are not yet verified.
