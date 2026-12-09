import { defineConfig } from "vite";

// In development the client is served by Vite on :5173 and the game server runs on :8080.
// Proxying /ws means the client can always connect to `<same host>/ws`, in dev and in
// production alike, with no hard-coded server URL.
export default defineConfig({
  server: {
    port: 5173,
    strictPort: true,
    proxy: {
      "/ws": { target: "ws://localhost:8080", ws: true },
    },
  },
});
