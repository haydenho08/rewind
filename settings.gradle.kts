rootProject.name = "lagless"

// sim:    pure, deterministic game simulation. No networking, no threads, no dependencies.
// server: authoritative Netty WebSocket server that drives the simulation.
include("sim", "server")
