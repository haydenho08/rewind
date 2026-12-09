plugins {
    application
}

val nettyVersion = "4.1.118.Final"

dependencies {
    implementation(project(":sim"))

    implementation("io.netty:netty-codec-http:$nettyVersion")
    implementation("io.netty:netty-handler:$nettyVersion")
    implementation("com.fasterxml.jackson.core:jackson-databind:2.18.2")

    implementation("org.slf4j:slf4j-api:2.0.16")
    runtimeOnly("org.slf4j:slf4j-simple:2.0.16")
    testRuntimeOnly("org.slf4j:slf4j-simple:2.0.16")
}

application {
    mainClass.set("dev.lagless.server.Main")
}
