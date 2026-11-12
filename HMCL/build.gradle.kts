import org.bluesilveemperor.hmcl.gradle.ci.GitHubActionUtils
import org.bluesilveemperor.hmcl.gradle.ci.JenkinsUtils
import org.bluesilveemperor.hmcl.gradle.l10n.CheckTranslations
import org.bluesilveemperor.hmcl.gradle.l10n.CreateLanguageList
import org.bluesilveemperor.hmcl.gradle.l10n.CreateLocaleNamesResourceBundle
import org.bluesilveemperor.hmcl.gradle.l10n.SyncTranslations
import org.bluesilveemperor.hmcl.gradle.l10n.UpsideDownTranslate
import org.bluesilveemperor.hmcl.gradle.pack.CreateDeb
import org.bluesilveemperor.hmcl.gradle.pack.ReleaseType
import org.bluesilveemperor.hmcl.gradle.utils.PropertiesUtils
import org.bluesilveemperor.hmcl.gradle.utils.OfficialBuildValueSource
import groovy.json.JsonSlurper
import java.net.URI
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.util.zip.ZipFile

plugins {
    alias(libs.plugins.shadow)
}

val projectConfig = PropertiesUtils.load(rootProject.file("config/project.properties").toPath())

val isOfficial = JenkinsUtils.IS_ON_CI || GitHubActionUtils.IS_ON_OFFICIAL_REPO

val versionType = System.getenv("VERSION_TYPE") ?: if (isOfficial) "nightly" else "unofficial"
val versionRoot = System.getenv("VERSION_ROOT") ?: projectConfig.getProperty("versionRoot") ?: "3"

val microsoftAuthId = System.getenv("MICROSOFT_AUTH_ID") ?: ""
val curseForgeApiKey = System.getenv("CURSEFORGE_API_KEY") ?: ""

val launcherExe = System.getenv("HMCL_LAUNCHER_EXE") ?: ""

// A tag-triggered release build passes the exact tag version (without the leading "v")
// via RELEASE_VERSION, bypassing the CI build-number/commit-suffix logic below.
val releaseVersion = System.getenv("RELEASE_VERSION")

val buildNumber = System.getenv("BUILD_NUMBER")?.toInt()
if (releaseVersion != null) {
    version = releaseVersion
} else if (buildNumber != null) {
    version = if (JenkinsUtils.IS_ON_CI && versionType == "dev") {
        "$versionRoot.0.$buildNumber"
    } else {
        "$versionRoot.$buildNumber"
    }
} else {
    val shortCommit = System.getenv("GITHUB_SHA")?.lowercase()?.substring(0, 7)
    version = if (shortCommit.isNullOrBlank()) {
        "$versionRoot.SNAPSHOT"
    } else if (isOfficial) {
        "$versionRoot.dev-$shortCommit"
    } else {
        "$versionRoot.unofficial-$shortCommit"
    }
}

val embedResources = configurations.register("embedResources")

base {
    archivesName.set("AyakaLeafLauncher")
}

dependencies {
    implementation(project(":HMCLCore"))
    implementation(project(":HMCLBoot"))
    implementation("libs:JFoenix")
    implementation(libs.jwebp)
    implementation(libs.fxsvgimage)
    implementation(libs.java.info)
    implementation(libs.monet.fx)
    implementation(libs.nayuki.qrcodegen)
    implementation(libs.uuid.tools)

    testImplementation(libs.jimfs)

    if (launcherExe.isBlank()) {
        implementation(libs.hmclauncher)
    }
}

fun digest(algorithm: String, bytes: ByteArray): ByteArray = MessageDigest.getInstance(algorithm).digest(bytes)

fun createChecksum(file: File) {
    val algorithms = linkedMapOf(
        "SHA-1" to "sha1",
        "SHA-256" to "sha256",
        "SHA-512" to "sha512"
    )

    algorithms.forEach { (algorithm, ext) ->
        File(file.parentFile, "${file.name}.$ext").writeText(
            digest(algorithm, file.readBytes()).joinToString(separator = "", postfix = "\n") { "%02x".format(it) }
        )
    }
}

fun attachSignature(jar: File) {
    val keyLocation = System.getenv("HMCL_SIGNATURE_KEY")
    if (keyLocation == null) {
        logger.warn("Missing signature key")
        return
    }

    val privatekey = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(File(keyLocation).readBytes()))
    val signer = Signature.getInstance("SHA512withRSA")
    signer.initSign(privatekey)
    ZipFile(jar).use { zip ->
        zip.stream()
            .sorted(Comparator.comparing { it.name })
            .filter { it.name != "META-INF/hmcl_signature" }
            .forEach {
                signer.update(digest("SHA-512", it.name.toByteArray()))
                signer.update(digest("SHA-512", zip.getInputStream(it).readBytes()))
            }
    }
    val signature = signer.sign()
    FileSystems.newFileSystem(URI.create("jar:" + jar.toURI()), emptyMap<String, Any>()).use { zipfs ->
        Files.newOutputStream(zipfs.getPath("META-INF/hmcl_signature")).use { it.write(signature) }
    }
}

tasks.withType<JavaCompile> {
    sourceCompatibility = "17"
    targetCompatibility = "17"
}

tasks.checkstyleMain {
    // Third-party code is not checked
    exclude("**/org/bluesilveemperor/hmcl/ui/image/apng/**")
}

val addOpens = listOf(
    "java.base/java.lang",
    "java.base/java.lang.reflect",
    "java.base/jdk.internal.loader",
    "javafx.base/com.sun.javafx.binding",
    "javafx.base/com.sun.javafx.event",
    "javafx.base/com.sun.javafx.runtime",
    "javafx.base/javafx.beans.property",
    "javafx.graphics/javafx.css",
    "javafx.graphics/javafx.stage",
    "javafx.graphics/javafx.scene",
    "javafx.graphics/com.sun.glass.ui",
    "javafx.graphics/com.sun.javafx.stage",
    "javafx.graphics/com.sun.javafx.util",
    "javafx.graphics/com.sun.prism",
    "javafx.controls/com.sun.javafx.scene.control",
    "javafx.controls/com.sun.javafx.scene.control.behavior",
    "javafx.graphics/com.sun.javafx.tk.quantum",
    "javafx.controls/javafx.scene.control",
    "javafx.controls/javafx.scene.control.skin",
    "jdk.attach/sun.tools.attach",
)

tasks.compileJava {
    options.compilerArgs.addAll(addOpens.map { "--add-exports=$it=ALL-UNNAMED" })
}

val createPropertiesFile = tasks.register<WriteProperties>("createPropertiesFile") {
    destinationFile.set(layout.buildDirectory.file("hmcl.properties"))
    encoding = "UTF-8"

    property("hmcl.version", project.version.toString())
    property("hmcl.add-opens", addOpens.joinToString(" "))
    System.getenv("GITHUB_SHA")?.let { property("hmcl.version.hash", it) }
    property("hmcl.version.type", versionType)
    property("hmcl.microsoft.auth.id", microsoftAuthId)
    property("hmcl.curseforge.apikey", curseForgeApiKey)
    property("hmcl.authlib-injector.version", libs.authlib.injector.get().version!!)
    property("hmcl.lwjgl-unsafe-agent.version", libs.lwjgl.unsafe.agent.get().version!!)
    property("hmcl.official", providers.of(OfficialBuildValueSource::class) {
        parameters.publicKeyFile.set(layout.projectDirectory.file("src/main/resources/assets/hmcl_signature_publickey.der"))
        parameters.privateKeyLocation.set(providers.environmentVariable("HMCL_SIGNATURE_KEY"))
        // Pin the AyakaLeafLauncher public key independently of the replaceable resource file.
        // AyakaLeafLauncher is a derivative of HMCL under HMCL’s license agreement; the software name
        // and the version series have been changed (AyakaLeafLauncher, 0.0.x) to distinguish it from
        // the original version, so pinning a new signing key pair complies with the license terms.
        parameters.expectedSha256.set("6749f366a0c64f7946833901432f4dc14c32a619c3c8158a8780247dcd0f6482")
    })
}

tasks.jar {
    enabled = false
    dependsOn(tasks["shadowJar"])
}

val jarPath = tasks.jar.get().archiveFile.get().asFile

tasks.shadowJar {
    dependsOn(createPropertiesFile)

    archiveClassifier.set(null as String?)

    exclude("**/package-info.class")
    exclude("META-INF/maven/**")

    exclude("META-INF/services/javax.imageio.spi.ImageReaderSpi")
    exclude("META-INF/services/javax.imageio.spi.ImageInputStreamSpi")

    listOf(
        "aix-*", "sunos-*", "openbsd-*", "dragonflybsd-*", "freebsd-*", "linux-*",
        "*-ppc", "*-ppc64le", "*-s390x", "*-armel",
    ).forEach { exclude("com/sun/jna/$it/**") }

    minimize {
        exclude(dependency("com.google.code.gson:.*:.*"))
        exclude(dependency("net.java.dev.jna:jna:.*"))
        exclude(dependency("libs:JFoenix:.*"))
        exclude(project(":HMCLBoot"))
    }

    manifest.attributes(
        "Created-By" to "Copyright(c) 2013-2026 The HMCL Authors",
        "Implementation-Version" to project.version.toString(),
        "Main-Class" to "org.bluesilveemperor.hmcl.Main",
        "Multi-Release" to "true",
        "Add-Opens" to addOpens.joinToString(" "),
        "Enable-Native-Access" to "ALL-UNNAMED",
        "Enable-Final-Field-Mutation" to "ALL-UNNAMED",
    )

    if (launcherExe.isNotBlank()) {
        into("assets") {
            from(file(launcherExe))
        }
    }

    doLast {
        attachSignature(jarPath)
        createChecksum(jarPath)
    }
}

tasks.processResources {
    dependsOn(upsideDownTranslate)
    dependsOn(createLocaleNamesResourceBundle)
    dependsOn(createLanguageList)

    into("assets/") {
        from(createPropertiesFile.flatMap { it.destinationFile })
        from(embedResources)
    }

    into("assets/lang") {
        from(createLanguageList.map { it.outputFile })
        from(upsideDownTranslate.map { it.outputFile })
        from(createLocaleNamesResourceBundle.map { it.outputDirectory })
    }
}

fun artifactFile(ext: String) = jarPath.resolveSibling(jarPath.nameWithoutExtension + '.' + ext)

val makeExecutables = tasks.register("makeExecutables") {
    val extensions = listOf("exe", "sh")

    dependsOn(tasks.jar)

    inputs.file(jarPath)
    outputs.files(extensions.map { artifactFile(it) })

    doLast {
        val jarContent = jarPath.readBytes()

        ZipFile(jarPath).use { zipFile ->
            for (extension in extensions) {
                val output = artifactFile(extension)
                val entry = zipFile.getEntry("assets/HMCLauncher.$extension")
                    ?: throw GradleException("HMCLauncher.$extension not found")

                output.outputStream().use { outputStream ->
                    zipFile.getInputStream(entry).use { it.copyTo(outputStream) }
                    outputStream.write(jarContent)
                }

                createChecksum(output)
            }
        }
    }
}

val makeDeb = tasks.register("makeDeb", CreateDeb::class) {
    dependsOn(makeExecutables)

    val debFile = layout.file(provider { artifactFile("deb") })

    val debChannel = when (versionType) {
        "stable" -> ReleaseType.STABLE
        "dev" -> ReleaseType.DEVELOPMENT
        else -> ReleaseType.NIGHTLY
    }

    version.set(project.version.toString())
    releaseType.set(debChannel)
    launcherClassName.set("org.bluesilveemperor.hmcl.Launcher")
    appShFile.set(layout.file(provider { artifactFile("sh") }))
    iconFile.set(layout.projectDirectory.file("image/hmcl.png"))
    outputFile.set(debFile)

    doLast {
        createChecksum(debFile.get().asFile)
    }
}

tasks.build {
    dependsOn(makeExecutables)
    dependsOn(makeDeb)
}

// Fallback repository for the offline OpenJFX resolution below: some
// `org.glavo.hmcl.openjfx` artifacts (e.g. the 17.0.8-loongarch64 channel) publish
// a POM whose parent POM was never uploaded to Maven Central, so metadata-based
// resolution fails even though the jar itself is available there. The `artifact()`
// metadata source skips POM parsing and fetches the jar directly, mirroring the
// runtime's direct-URL download of the same files. The content filter keeps this
// repository from serving anything but the affected group.
repositories {
    maven {
        name = "OpenjfxArtifactOnly"
        url = uri(System.getenv("MAVEN_CENTRAL_REPO").takeUnless { it.isNullOrBlank() } ?: "https://repo.maven.apache.org/maven2")
        metadataSources {
            artifact()
        }
        content {
            includeGroup("org.glavo.hmcl.openjfx")
        }
    }
}

// ----------------------------------------------------------------------------
// Offline distribution jars (self-extracting jars with embedded OpenJFX)
//
// `gradlew :HMCL:offlineJars` assembles one `HMCL-<version>-offline-<platform>.jar`
// per platform listed in `src/main/resources/assets/openjfx-dependencies.json`.
// Each jar is a copy of the regular main jar plus that platform's OpenJFX modules
// (all channels) injected under `assets/openjfx-offline/<platform>/`, re-signed with
// the standard signature chain. At startup `SelfDependencyPatcher` extracts the
// embedded modules into the local dependency cache, so a fresh machine without
// network can complete the first launch. The regular `build` never triggers any of
// these tasks or downloads.
// ----------------------------------------------------------------------------

/// One OpenJFX module entry of `openjfx-dependencies.json` (single source of truth
/// shared by the build side and the runtime side).
data class OpenjfxDependency(
    val platform: String,
    val channel: String,
    val groupId: String,
    val artifactId: String,
    val version: String,
    val classifier: String,
    val sha1: String,
) {
    /// Maven artifact file name; must stay identical to `DependencyDescriptor.filename()`.
    val filename: String get() = "$artifactId-$version-$classifier.jar"
}

/// All OpenJFX dependencies grouped by platform and channel, read from the shared json manifest.
val openjfxOfflinePlatforms: Map<String, Map<String, List<OpenjfxDependency>>> =
    @Suppress("UNCHECKED_CAST")
    (JsonSlurper().parse(file("src/main/resources/assets/openjfx-dependencies.json"))
            as Map<String, Map<String, List<Map<String, String>>>>)
        .mapValues { (platform, channels) ->
            channels.mapValues { (channel, entries) ->
                entries.map { entry ->
                    OpenjfxDependency(
                        platform = platform,
                        channel = channel,
                        groupId = entry.getValue("groupId"),
                        artifactId = entry.getValue("artifactId"),
                        version = entry.getValue("version"),
                        classifier = entry.getValue("classifier"),
                        sha1 = entry.getValue("sha1"),
                    )
                }
            }
        }

/// Build cache holding the SHA-1 verified OpenJFX jars for offline jar assembly.
val openjfxOfflineCacheDir = layout.buildDirectory.dir("openjfx-offline-cache")

/// SHA-1 hex digest of a file.
fun sha1Of(file: File): String =
    MessageDigest.getInstance("SHA-1").digest(file.readBytes())
        .joinToString(separator = "") { "%02x".format(it) }

// Per platform: one dedicated non-transitive configuration per channel (modern and
// classic hold different versions of the same modules, so they cannot share a
// single configuration without losing one side to conflict resolution), plus a
// cache preparation task that resolves, downloads and SHA-1 verifies the OpenJFX
// jars from Maven Central into `build/openjfx-offline-cache/`.
val prepareOpenjfxOfflineCacheTasks: Map<String, Task> = openjfxOfflinePlatforms.mapValues { (platform, channels) ->
    val channelArtifacts = channels.mapValues { (channel, deps) ->
        val configuration = configurations.create("openjfxOffline-$platform-$channel") {
            description = "OpenJFX $channel-channel runtime artifacts for the $platform offline distribution jar"
            isCanBeConsumed = false
            isCanBeResolved = true
            isTransitive = false
        }
        deps.forEach { dep ->
            configuration.dependencies.add(
                dependencies.create(
                    mapOf(
                        "group" to dep.groupId,
                        "name" to dep.artifactId,
                        "version" to dep.version,
                        "classifier" to dep.classifier,
                        "ext" to "jar",
                    )
                )
            )
        }
        configuration.incoming.artifacts
    }

    val cachePlatformDir = openjfxOfflineCacheDir.map { it.dir(platform) }

    tasks.register("prepareOpenjfxOfflineCache-$platform") {
        group = "offline distribution"
        description = "Resolves, downloads and SHA-1 verifies the OpenJFX jars for $platform into the offline build cache"

        channelArtifacts.values.forEach { artifacts -> inputs.files(artifacts.artifactFiles) }
        outputs.dir(cachePlatformDir)

        doLast {
            // Modern and classic jars never share a file name (the version is part of
            // the name), so a name-keyed merge across channels is unambiguous.
            val resolvedByName = channelArtifacts.values
                .flatMap { artifacts -> artifacts.resolvedArtifacts.get() }
                .associateBy { it.file.name }
            val allDeps = channels.values.flatten()
            val cacheDir = cachePlatformDir.get().asFile
            for (dep in allDeps) {
                val source = resolvedByName[dep.filename]
                    ?: throw GradleException(
                        "Resolved OpenJFX artifact ${dep.filename} ($platform) not found; resolved files: ${resolvedByName.keys}"
                    )
                val target = cacheDir.resolve(dep.filename)
                target.parentFile.mkdirs()
                // Re-copy when the cache entry is missing or corrupted.
                if (!target.isFile || sha1Of(target) != dep.sha1)
                    source.file.copyTo(target, overwrite = true)
                val actualSha1 = sha1Of(target)
                if (actualSha1 != dep.sha1)
                    throw GradleException(
                        "SHA-1 mismatch for ${platform}/${dep.filename}: expected ${dep.sha1}, but got $actualSha1"
                    )
            }
        }
    }.get()
}

// Per platform: assemble an offline distribution jar as a copy of the regular main jar
// plus the platform's cached OpenJFX jars (all channels) injected under
// `assets/openjfx-offline/<platform>/`, then re-run the standard signature chain so
// `IntegrityChecker` keeps accepting the offline jar. The regular jar bytes are never
// modified (decision D3).
val offlineJarTasks: List<Task> = openjfxOfflinePlatforms.map { (platform, channels) ->
    val deps = channels.values.flatten()
    val prepareTask = prepareOpenjfxOfflineCacheTasks.getValue(platform)
    val cachePlatformDir = openjfxOfflineCacheDir.map { it.dir(platform) }
    val outputFile = layout.buildDirectory.file("libs/HMCL-${project.version}-offline-$platform.jar")

    tasks.register("offlineJar-$platform") {
        group = "offline distribution"
        description = "Assembles HMCL-${project.version}-offline-$platform.jar, a self-extracting jar embedding the $platform OpenJFX runtime"

        dependsOn(tasks.jar)
        dependsOn(prepareTask)

        inputs.file(jarPath)
        inputs.files(deps.map { cachePlatformDir.get().file(it.filename) })
        outputs.file(outputFile)

        doLast {
            val jar = outputFile.get().asFile
            jar.parentFile.mkdirs()

            // Start from a byte copy of the regular main jar.
            jarPath.copyTo(jar, overwrite = true)

            val cacheDir = cachePlatformDir.get().asFile
            FileSystems.newFileSystem(URI.create("jar:" + jar.toURI()), emptyMap<String, Any>()).use { zipfs ->
                // Drop the stale signature of the base jar: it no longer matches once the
                // embedded resources are injected, and attachSignature re-creates it below.
                val signaturePath = zipfs.getPath("META-INF/hmcl_signature")
                if (Files.exists(signaturePath))
                    Files.delete(signaturePath)

                for (dep in deps) {
                    // Defensive re-verification before embedding: the build cache was
                    // already verified by the prepare task, this guards against manual
                    // tampering in between.
                    val source = cacheDir.resolve(dep.filename)
                    val actualSha1 = sha1Of(source)
                    if (actualSha1 != dep.sha1)
                        throw GradleException(
                            "SHA-1 mismatch for ${platform}/${dep.filename}: expected ${dep.sha1}, but got $actualSha1"
                        )
                    // The zip filesystem does not create intermediate directories on copy.
                    Files.createDirectories(zipfs.getPath("assets/openjfx-offline/$platform"))
                    Files.copy(
                        source.toPath(),
                        zipfs.getPath("assets/openjfx-offline/$platform/${dep.filename}"),
                        StandardCopyOption.REPLACE_EXISTING,
                    )
                }
            }

            attachSignature(jar)
            createChecksum(jar)
        }
    }.get()
}

// Aggregate entry point: `gradlew :HMCL:offlineJars` builds all platforms at once.
// Deliberately NOT wired into `build`/`assemble` so regular builds stay download-free.
tasks.register("offlineJars") {
    group = "offline distribution"
    description = "Assembles HMCL-<version>-offline-<platform>.jar for all ${openjfxOfflinePlatforms.size} platforms"

    dependsOn(offlineJarTasks)
}

fun parseToolOptions(options: String?): MutableList<String> {
    if (options == null)
        return mutableListOf()

    val builder = StringBuilder()
    val result = mutableListOf<String>()

    var offset = 0

    loop@ while (offset < options.length) {
        val ch = options[offset]
        if (Character.isWhitespace(ch)) {
            if (builder.isNotEmpty()) {
                result += builder.toString()
                builder.clear()
            }

            while (offset < options.length && Character.isWhitespace(options[offset])) {
                offset++
            }

            continue@loop
        }

        if (ch == '\'' || ch == '"') {
            offset++

            while (offset < options.length) {
                val ch2 = options[offset++]
                if (ch2 != ch) {
                    builder.append(ch2)
                } else {
                    continue@loop
                }
            }

            throw GradleException("Unmatched quote in $options")
        }

        builder.append(ch)
        offset++
    }

    if (builder.isNotEmpty()) {
        result += builder.toString()
    }

    return result
}

// Tests use the same JavaFX reflective access as the packaged application.
tasks.withType<Test> {
    jvmArgs(addOpens.map { "--add-opens=$it=ALL-UNNAMED" })
}

// For IntelliJ IDEA
tasks.withType<JavaExec> {
    if (name != "run") {
        jvmArgs(addOpens.map { "--add-opens=$it=ALL-UNNAMED" })
//        if (javaVersion >= JavaVersion.VERSION_24) {
//            jvmArgs("--enable-native-access=ALL-UNNAMED")
//        }
    }
}

tasks.register<JavaExec>("run") {
    dependsOn(tasks.jar)

    group = "application"

    classpath = files(jarPath)
    workingDir = rootProject.rootDir

    val vmOptions = parseToolOptions(System.getenv("HMCL_JAVA_OPTS") ?: "-Xmx1g")
    if (vmOptions.none { it.startsWith("-Dhmcl.offline.auth.restricted=") })
        vmOptions += "-Dhmcl.offline.auth.restricted=false"

    jvmArgs(vmOptions)

    val hmclJavaHome = System.getenv("HMCL_JAVA_HOME")
    if (hmclJavaHome != null) {
        this.executable(
            file(hmclJavaHome).resolve("bin")
                .resolve(if (System.getProperty("os.name").lowercase().startsWith("windows")) "java.exe" else "java")
        )
    }

    doFirst {
        logger.quiet("HMCL_JAVA_OPTS: {}", vmOptions)
        logger.quiet("HMCL_JAVA_HOME: {}", hmclJavaHome ?: System.getProperty("java.home"))
    }
}

// Check Translations

tasks.register<CheckTranslations>("checkTranslations") {
    val dir = layout.projectDirectory.dir("src/main/resources/assets/lang")

    englishFile.set(dir.file("I18N.properties"))
    simplifiedChineseFile.set(dir.file("I18N_zh_Hans.properties"))
    traditionalChineseFile.set(dir.file("I18N_zh_Hant.properties"))
    classicalChineseFile.set(dir.file("I18N_lzh.properties"))
}

// l10n

tasks.register<SyncTranslations>("syncTranslations") {
    group = "localization"
    description = "Synchronizes translation keys and blank lines with I18N.properties."

    val dir = layout.projectDirectory.dir("src/main/resources/assets/lang")
    sourceFile.set(dir.file("I18N.properties"))
    translationFiles.from(fileTree(dir) { include("I18N_*.properties") })
}

val generatedDir = layout.buildDirectory.dir("generated")

val upsideDownTranslate = tasks.register<UpsideDownTranslate>("upsideDownTranslate") {
    inputFile.set(layout.projectDirectory.file("src/main/resources/assets/lang/I18N.properties"))
    outputFile.set(generatedDir.map { it.file("generated/i18n/I18N_en_Qabs.properties") })
}

val createLanguageList = tasks.register<CreateLanguageList>("createLanguageList") {
    resourceBundleDir.set(layout.projectDirectory.dir("src/main/resources/assets/lang"))
    resourceBundleBaseName.set("I18N")
    additionalLanguages.set(listOf("en-Qabs"))
    outputFile.set(generatedDir.map { it.file("languages.json") })
}

val createLocaleNamesResourceBundle =
    tasks.register<CreateLocaleNamesResourceBundle>("createLocaleNamesResourceBundle") {
        dependsOn(createLanguageList)

        languagesFile.set(createLanguageList.flatMap { it.outputFile })
        outputDirectory.set(generatedDir.map { it.dir("generated/LocaleNames") })
    }

