plugins {
    application
}

dependencies {
    // The bots link the server's own codecs, so they speak exactly the real protocol.
    implementation(project(":server"))
    implementation(project(":sim"))
    implementation("com.fasterxml.jackson.core:jackson-databind:2.18.2")
}

application {
    mainClass.set("dev.lagless.loadtest.LoadTest")
}

tasks.named<JavaExec>("run") {
    // Pass arguments with: .\gradlew.bat :loadtest:run --args="--bots 64 --shoot"
    standardOutput = System.out
}
