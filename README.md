# CopyCat
Android chess replicas · Kotlin + Jetpack Compose.

## Iteration 1 — interface foundation
- Dark/lime design, cream/black pawn icon, animated navigation and overlay menus.
- Five locally saved replica profiles, creation, duplicate prevention and confirmed deletion.
- 20–500 requested games, four time controls, color selection, player name and 100–3200 Elo, gallery avatar.
- Immersive mode and display-cutout padding.
- Full-screen game layout preview; no actual gameplay or running clocks yet.
- No synthetic ratings, analysis estimates, or imported games.

## Build
JDK 17, Gradle 8.9, Android SDK 35: `gradle :app:assembleDebug`.
## Remaining iterations
2. Chess rules/library, board assets, sounds, moves/premoves, clocks, PGN.
3. Chess.com import, Maia/Stockfish, background analysis, profiles by time control.
4. Personalization, timing, estimated Elo, validation, bot premoves.
5. Integration, stability, APK and UX tests.
6. Similarity improvements, analysis performance and final fixes.
Actual 60 FPS and engine performance require Android device tests.
