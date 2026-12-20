# Nearby Chess

In the Chess picker tap **Nearby → Host nearby game**. On the guest phone, join the Wi-Fi shown in the first QR (or Settings), stay connected even if there is no internet, then open the board with the second QR. The host plays White. Keep the host screen open; leaving that Activity ends the game. **Pass and play** works without Wi-Fi permission.

Before a flight: test with both phones in airplane mode and re-enable Wi-Fi, if permitted. Verify the host can start a local-only hotspot, the guest stays connected without internet, both colors can play, the guest can reload, and closing the host shuts down the network. Test on Android Chrome and iPhone Safari separately.

All assets are bundled. The host validates moves with chess.js 0.10.3 (BSD-2-Clause, see bundled LICENSE), running locally in Rhino. No cloud service or public Wi-Fi is required. The session is temporary and is not a rated FIDE tournament (repetition and 50-move draws are automatic).
