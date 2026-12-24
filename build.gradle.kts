plugins {
    id("net.fabricmc.fabric-loom") version "1.20.2"
}

val localMaven = layout.projectDirectory.dir("local-maven").asFile

repositories {
    if (localMaven.isDirectory) {
        maven {
            url = uri(localMaven)
        }
    }
    ivy {
        name = "VantablackInternalMods"
        url = uri("https://cdn.vantablack4.com/mods")
        patternLayout {
            artifact("[module]/[artifact]-[revision].[ext]")
        }
        metadataSources {
            artifact()
        }
        content {
            includeModule("com.vantablack4.mc", "mod-characters")
        }
    }
}

val minecraftVersion = property("minecraft_version").toString()
val javaVersion = property("java_version").toString()
val fabricLoaderVersion = property("fabric_loader_version").toString()
val fabricApiVersion = property("fabric_api_version").toString()
val modVersion = property("mod_version").toString()
val modCharactersVersion = providers.gradleProperty("mod_characters_version").orElse("0.1.38").get()
val mavenGroup = property("maven_group").toString()
val archivesBaseName = property("archives_base_name").toString()
val zstdVersion = property("zstd_version").toString()

group = mavenGroup
version = providers.gradleProperty("publishVersion").orElse(modVersion).get()

base {
    archivesName.set(archivesBaseName)
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(javaVersion))
    }
    withSourcesJar()
}

sourceSets {
    main {
        java.setSrcDirs(listOf("src/main/java", "headdb-api/src/main/java", "headdb-core/src/main/java"))
    }
    test {
        java.setSrcDirs(listOf("src/test/java", "headdb-api/src/test/java", "headdb-core/src/test/java"))
    }
}

loom {
    splitEnvironmentSourceSets()
    mods {
        create("mod_headdb") {
            sourceSet(sourceSets["main"])
        }
    }
}

// Server GameTests: mod-characters runs with its gateway switched off, and the tests answer permissions, not LuckPerms.
// They need mod-gateway, which only a local Maven has; CI builds from the public artifacts and goes without them.
if (localMaven.isDirectory) {
    fabricApi.configureTests {
        createSourceSet.set(true)
        modId.set("mod_headdb_gametest")
        enableGameTests.set(true)
        enableClientGameTests.set(false)
        eula.set(true)
        clearRunDirectory.set(true)
    }
    loom.runs.named("gameTest") {
        property("vantablack.gateway.enabled", "false")
        // Without an address mod-characters reports to the production API, even from a test.
        property("vantablack.apiBaseUrl", "http://127.0.0.1:9")
        property("fabric-api.gametest.report-file", layout.buildDirectory.file("reports/gametest/server.xml").get().asFile.absolutePath)
    }
    // The loader reads the first file before it checks what mod_headdb depends on; the second keeps the test server
    // from downloading the real head database.
    tasks.matching { it.name == "runGameTest" }.configureEach {
        val config = layout.buildDirectory.dir("run/gameTest/config").get().asFile
        doFirst {
            config.resolve("mod_headdb").mkdirs()
            config.resolve("fabric_loader_dependencies.json")
                .writeText("""{"version": 1, "overrides": {"mod_headdb": {"-depends": {"luckperms": "*"}}}}""")
            config.resolve("mod_headdb/config.properties").writeText("startup.load-cache=false\nstartup.refresh-remote=false\n")
        }
    }
    dependencies {
        add("gametestImplementation", "com.vantablack4.mc:mod-gateway:${property("mod_gateway_version")}")
    }
}

dependencies {
    minecraft("com.mojang:minecraft:$minecraftVersion")
    implementation("net.fabricmc:fabric-loader:$fabricLoaderVersion")
    implementation("net.fabricmc.fabric-api:fabric-api:$fabricApiVersion")
    implementation("com.vantablack4.mc:mod-characters:$modCharactersVersion")
    implementation(include("com.github.luben:zstd-jni:$zstdVersion")!!)
    compileOnly("org.jetbrains:annotations:24.0.0")
    testCompileOnly("org.jetbrains:annotations:24.0.0")
    testImplementation("org.junit.jupiter:junit-jupiter:5.14.1")
    testImplementation("org.assertj:assertj-core:3.27.3")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.14.1")
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(javaVersion.toInt())
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
}

tasks.processResources {
    inputs.property("version", project.version)
    filesMatching("fabric.mod.json") {
        expand("version" to project.version)
    }
}

tasks.jar {
    from("LICENSE")
    from("LICENSES") {
        into("LICENSES")
    }
}
