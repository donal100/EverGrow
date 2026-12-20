# Nearby Games

In the chess picker tap **Nearby**, choose a game, then select **Host nearby game**. The guest first joins your local-only Wi-Fi, then scans the second QR to open the game in their browser. Keep the host screen open. **Pass and play** uses the same board on one phone without Wi-Fi permissions.

- **Chess:** chess.js 0.10.3 (BSD-2-Clause, see bundled LICENSE).
- **English draughts (8×8):** forced captures, multi-jumps, crowning ends the turn, and automatic draw detection.
- **Connect 4:** standard 7×6 gravity board.
- **Schotten Totten:** base game, no tactics cards. Each player sees only their own hand; on a shared phone, the next hand is concealed until they reveal it. Early claims use only already-played cards as evidence. When no card can be placed, the game still lets players resolve claimable stones. Original interface; no publisher artwork.

Rules are enforced on the host. Board assets are bundled; no cloud, account, or internet connection is needed. Sessions are temporary. Always test your device pair on the ground before relying on it in flight.

Schotten Totten lays all nine stones out in one row in landscape. A host can provide a personal PNG tile sheet at `filesDir/downloads/schotten-stones.png` (nine equally tall tiles stacked vertically, maximum 1 MiB). During the game, only the host and invited opponent can fetch the optional sheet. If absent, the board uses its built-in illustrated stones. No publisher image is included in the repository or APK.
