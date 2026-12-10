# Recording the comparison GIF

`docs/media/netcode-150ms.gif` shows the same scripted 6 s of movement three times at 150 ms
RTT (±10 ms jitter): naive, with prediction + reconciliation, and with entity interpolation
too. It's recorded from a real client, not drawn.

Why headless Chrome: a browser tab that isn't on screen throttles its timers to about once a
second, which would break both the recording and the game's own 30 Hz input loop. Headless
pages are never throttled.

1. Run the server (`.\gradlew.bat :server:run`), the dev client (`cd client; npm run dev`) and
   one walking bot (`cd client; npm run bot -- 1`).
2. `node tools/gif/receiver.mjs` (writes posted frames to `tools/gif/frames/`).
3. Start headless Chrome with a throwaway profile:
   `& "C:\Program Files\Google\Chrome\Application\chrome.exe" --headless=new --remote-debugging-port=9333 --user-data-dir="$env:TEMP\lagless-chrome" http://localhost:5173/`
4. `node tools/gif/cdp-record.mjs 9333`: joins, then for each mode walks the player to the same
   start point (not recorded), switches the netcode settings, and records 120 frames at 20 fps
   (`recorder.js`, using the dev-build `window.lagless` hook). The label bar shows the keys
   held at that instant, so input lag is visible as the gap between the arrow and the motion.
5. `python tools/gif/stitch.py` (needs Pillow).
