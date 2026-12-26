plugins {
    java
    application
}

group = "commander"
version = "1.0.0"

repositories {
    mavenCentral()
}

dependencies {
    // Raw terminal access on Windows consoles, macOS and Linux
    implementation("org.jline:jline-terminal:4.7.1")
    implementation("org.jline:jline-terminal-jni:4.7.1")
    // Pseudo terminal for the persistent subshell
    implementation("org.jetbrains.pty4j:pty4j:0.13.4")
    // Windows console input and clipboard
    implementation("net.java.dev.jna:jna:5.14.0")
    implementation("net.java.dev.jna:jna-platform:5.14.0")
    // Archives
    implementation("org.apache.commons:commons-compress:1.28.0")
    implementation("org.tukaani:xz:1.13")
    implementation("com.github.luben:zstd-jni:1.5.7-4")
    // Remote file systems
    implementation("com.github.mwiede:jsch:2.28.10")
    implementation("commons-net:commons-net:3.13.0")
    runtimeOnly("org.slf4j:slf4j-nop:2.0.17")

    testImplementation(platform("org.junit:junit-bom:6.0.0"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    // In-process servers for the remote file system tests
    testImplementation("org.apache.sshd:sshd-sftp:2.15.0")
    testImplementation("org.apache.ftpserver:ftpserver-core:1.2.1")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

application {
    mainClass = "commander.Main"
    applicationName = "commander"
    applicationDefaultJvmArgs = listOf("--enable-native-access=ALL-UNNAMED", "-XX:+UseSerialGC", "-XX:TieredStopAtLevel=1", "-Xshare:auto")
}

tasks.withType<JavaCompile> {
    options.encoding = "UTF-8"
    options.release = 21
}

// Also covers the task IntelliJ IDEA creates for a main class: neither has a terminal, so open a window
tasks.withType<JavaExec>().configureEach {
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    systemProperty("commander.window", "true")
}

tasks.test {
    useJUnitPlatform()
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    // keep the tests away from the real home directory
    val home = layout.buildDirectory.dir("test-home").get().asFile
    doFirst { home.mkdirs() }
    systemProperty("user.home", home.path)
    environment("COMMANDER_HOME", home.resolve("config").path)
    maxParallelForks = 2
}

// Single self-contained executable jar: java -jar commander.jar
val fatJar = tasks.register<Jar>("fatJar") {
    group = "build"
    description = "Builds one runnable jar that contains every dependency"
    archiveFileName = "commander.jar"
    destinationDirectory = layout.buildDirectory
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    manifest {
        attributes(
            "Main-Class" to "commander.Main",
            "Implementation-Version" to project.version,
            "Enable-Native-Access" to "ALL-UNNAMED",
            "Multi-Release" to "true",
        )
    }
    from(sourceSets.main.get().output)
    dependsOn(configurations.runtimeClasspath)
    from({ configurations.runtimeClasspath.get().filter { it.name.endsWith("jar") }.map { zipTree(it) } })
    exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA", "module-info.class", "META-INF/versions/*/module-info.class")
}

tasks.assemble { dependsOn(fatJar) }
