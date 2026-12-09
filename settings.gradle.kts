rootProject.name = "lagless"

// sim:    pure, deterministic game simulation. No networking, no threads, no dependencies.
// server: authoritative Netty WebSocket server that drives the simulation.
// loadtest: headless Java bots that speak the binary protocol, for load testing (Stage 5).
include("sim", "server", "loadtest")
