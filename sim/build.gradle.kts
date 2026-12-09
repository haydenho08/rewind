// The simulation has zero runtime dependencies on purpose: it must be pure and
// deterministic so the server (and later the bot client) can run it identically.

dependencies {
    // Test-only: read/write the shared cross-language test vectors.
    testImplementation("com.fasterxml.jackson.core:jackson-databind:2.18.2")
}

tasks.test {
    // Shared with the TypeScript client tests, so both languages check the same numbers.
    systemProperty("lagless.vectorsDir", rootProject.file("shared/test-vectors").absolutePath)
}
