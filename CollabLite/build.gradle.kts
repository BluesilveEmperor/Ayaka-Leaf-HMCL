// CollabLite: the cross-platform zero-dependency collaboration guest client
// (US11). Deliberately isolated from HMCL/HMCLCore/HMCLBoot so the jlink
// runtime stays minimal (java.base + java.desktop + java.net.http +
// jdk.crypto.ec); it must never grow a dependency on the main application.

import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest
import java.util.zip.ZipFile

plugins {
    application
}

// The package version follows the release pipeline: a tag-triggered build
// passes the exact tag version via RELEASE_VERSION (the same contract as
// the main application's build script); otherwise the root project version
// applies.
version = System.getenv("RELEASE_VERSION") ?: rootProject.version

dependencies {
    // Compile-only annotations for the repository-wide nullability style
    // (@NotNullByDefault/@Nullable): they carry CLASS retention and never
    // enter the jar or the jlink image, so the zero-dependency promise and
    // the <=50 MB package budget stay intact.
    compileOnly(libs.jetbrains.annotations)

    // Otherwise intentionally empty: CollabLite is a plain Java 17 + Swing
    // application with no runtime dependencies; the pairing contract is
    // implemented locally (aligned line by line with the main application's
    // CollabPairingService) so the jlink image stays minimal.
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

tasks.withType<JavaCompile> {
    sourceCompatibility = "17"
    targetCompatibility = "17"
}

application {
    mainClass.set("org.bluesilveemperor.hmcl.collablite.CollabLiteApp")
}

val jarPath = tasks.jar.get().archiveFile.get().asFile

tasks.jar {
    manifest.attributes(
        "Created-By" to "Copyright(c) 2013-2026 The HMCL Authors",
        "Implementation-Version" to project.version.toString(),
        "Main-Class" to "org.bluesilveemperor.hmcl.collablite.CollabLiteApp",
    )
}

// ----------------------------------------------------------------------------
// jlink packaging
//
// `gradlew :CollabLite:packageCollabLite` assembles one self-contained zip
// per target platform in `build/distribution/`: the jlink runtime image
// (java.base, java.desktop, java.net.http, jdk.crypto.ec), the application
// jar, the platform's EasyTier v2.6.4 executables and a launcher script,
// plus a SHA-256 checksum sidecar and a <=50 MB size guard (FR-042/FR-044).
// The task is deliberately not wired into `build`/`assemble` so regular
// builds stay download-free, mirroring the main application's offlineJars
// strategy.
//
// A jlink image can only be produced for the running JVM's platform, or
// cross-targeted when the target JDK is provided via
// `-PcollabLiteJdk.<platform>=<jdk home>` (the host `jlink` then resolves
// the modules from the target JDK's `jmods` directory). Every other
// platform skips with an explanation instead of failing, so the aggregate
// entry point stays runnable on every machine while the release pipeline
// builds each package on its matching matrix leg.
// ----------------------------------------------------------------------------

/// The fixed EasyTier release embedded by the CollabLite packages;
/// identical to the main application's `EasyTierManager` pin.
val EASYTIER_VERSION = "2.6.4"

/// One CollabLite target platform with its pinned EasyTier release archive
/// and per-executable SHA-256 digests, mirroring the main application's
/// `EasyTierManager` pin table so the build and the runtime
/// (`NetworkJoiner`) verify the very same files (FR-043).
data class CollabLitePlatform(
    val name: String,
    val archiveName: String,
    val archiveDigest: String,
    val coreFile: String,
    val coreDigest: String,
    val cliFile: String,
    val cliDigest: String,
)

/// The platforms CollabLite ships a self-contained package for.
val collabLitePlatforms = listOf(
    CollabLitePlatform(
        name = "windows-x86_64",
        archiveName = "easytier-windows-x86_64-v$EASYTIER_VERSION.zip",
        archiveDigest = "27af91e270e554709b048bd32327fefd2dfce5062ae1e8701af7550c6f525f84",
        coreFile = "easytier-core.exe",
        coreDigest = "da7eb2d24b5416f3d3407636949e964a0750e3f9dc53a828cb6799a57ead445d",
        cliFile = "easytier-cli.exe",
        cliDigest = "d8783e851e944b44a9b71b39fd02f227ec0a2a82b3165c55ead5dd32dcde53a1",
    ),
    CollabLitePlatform(
        name = "macos-arm64",
        archiveName = "easytier-macos-aarch64-v$EASYTIER_VERSION.zip",
        archiveDigest = "4be1882d1aa36d31c1d6ba0596f2cf8a097e371f8da124212324b2e0f8df7e4b",
        coreFile = "easytier-core",
        coreDigest = "6478a522b8637e2bd2ad3adad66ed04a71b35f832bd9889bffaf1863262f6ddf",
        cliFile = "easytier-cli",
        cliDigest = "c700c4fee1a7f35fcc1a048520d40cea477b6cf7bf6d75f423fe1642c1ebc75d",
    ),
    CollabLitePlatform(
        name = "linux-x86_64",
        archiveName = "easytier-linux-x86_64-v$EASYTIER_VERSION.zip",
        archiveDigest = "61b659eaedba658fa66fe47d17e1426cdd77e5d02fa15fed447bb4357c09dfd6",
        coreFile = "easytier-core",
        coreDigest = "35b854e0c5853c02733870488c977200f6aa06d09c08d5dc7f9f9e150e7be8d5",
        cliFile = "easytier-cli",
        cliDigest = "8da66644ec50dcf618fccf76780991f52dfbe2939797abc0efe0ef4d4c4d3383",
    ),
)

/// The maximum size of one CollabLite platform package (FR-042).
val COLLAB_LITE_MAX_PACKAGE_BYTES = 50L * 1024 * 1024

/// The JDK modules required by the CollabLite runtime image.
val collabLiteModules = listOf(
    "java.base",
    "java.desktop",
    "java.net.http",
    "jdk.crypto.ec",
)

/// The platform identifier of the JVM running this build, in the same
/// `<os>-<arch>` scheme as [CollabLitePlatform.name].
val currentJvmPlatform: String = run {
    val os = System.getProperty("os.name").lowercase()
    val arch = System.getProperty("os.arch").lowercase()
    val osName = when {
        os.contains("windows") -> "windows"
        os.contains("linux") -> "linux"
        os.contains("mac") || os.contains("darwin") -> "macos"
        else -> os.replace(' ', '-')
    }
    val archName = when (arch) {
        "x86_64", "amd64" -> "x86_64"
        "aarch64", "arm64" -> "arm64"
        else -> arch
    }
    "$osName-$archName"
}

/// The jlink binary of the JVM running this build.
val hostJlinkBinary = File(
    System.getProperty("java.home"),
    if (currentJvmPlatform.startsWith("windows")) "bin/jlink.exe" else "bin/jlink",
)

/// Build cache holding the digest-verified EasyTier executables.
val collabLiteEasyTierCache = layout.buildDirectory.dir("easytier-cache")

/// SHA-256 hex digest of a file.
fun sha256Of(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(81920)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) {
                break
            }
            digest.update(buffer, 0, read)
        }
    }
    return digest.digest().joinToString(separator = "") { "%02x".format(it) }
}

/// Verifies one component's pinned digest or fails the build.
fun verifyDigestOrThrow(file: File, expectedDigest: String) {
    val actualDigest = sha256Of(file)
    if (actualDigest != expectedDigest) {
        throw GradleException(
            "SHA-256 mismatch for ${file.name}: expected $expectedDigest, but got $actualDigest"
        )
    }
}

/// Downloads the pinned EasyTier release archive of the platform from the
/// official sources — Gitee first, then GitHub and its mirrors, mirroring
/// the main application's source list — trying them in order and failing
/// when all are unreachable.
fun downloadEasyTier(platform: CollabLitePlatform, archive: File, logger: org.gradle.api.logging.Logger) {
    val github = "https://github.com/EasyTier/EasyTier/releases/download/v$EASYTIER_VERSION/${platform.archiveName}"
    val sources = listOf(
        "https://gitee.com/easytier/EasyTier/releases/download/v$EASYTIER_VERSION/${platform.archiveName}",
        github,
        "https://ghfast.top/$github",
        "https://gh-proxy.com/$github",
    )
    var last: Exception? = null
    for (source in sources) {
        try {
            logger.lifecycle("Downloading {} from {}", platform.archiveName, source)
            val connection = URI.create(source).toURL().openConnection() as HttpURLConnection
            connection.connectTimeout = 30_000
            connection.readTimeout = 10 * 60_000
            connection.instanceFollowRedirects = true
            connection.setRequestProperty("User-Agent", "AyakaLeafLauncher")
            try {
                connection.inputStream.use { input ->
                    archive.outputStream().use { output -> input.copyTo(output) }
                }
            } finally {
                connection.disconnect()
            }
            return
        } catch (failure: Exception) {
            logger.warn("CollabLite EasyTier source failed: {} ({})", source, failure.message)
            last = failure
        }
    }
    throw GradleException("All CollabLite EasyTier sources failed for ${platform.archiveName}", last)
}

/// Extracts one archive entry by its simple file name, mirroring the main
/// application's suffix match, verifying its pinned digest before moving it
/// into place.
fun extractVerifiedEntry(zip: ZipFile, fileName: String, expectedDigest: String, target: File) {
    val entry = zip.entries().asSequence()
        .firstOrNull { entry ->
            val name = entry.name.replace('\\', '/')
            name == fileName || name.endsWith("/$fileName")
        }
        ?: throw GradleException("$fileName not found in the EasyTier archive")
    val temp = File(target.parentFile, target.name + ".tmp")
    zip.getInputStream(entry).use { input ->
        temp.outputStream().use { output -> input.copyTo(output) }
    }
    try {
        verifyDigestOrThrow(temp, expectedDigest)
    } catch (failure: GradleException) {
        temp.delete()
        throw failure
    }
    temp.setExecutable(true, false)
    if (!temp.renameTo(target)) {
        temp.copyTo(target, overwrite = true)
        temp.delete()
    }
    target.setExecutable(true, false)
}

/// Copies one locally provisioned executable after verifying its pinned
/// digest, so an offline build can never embed a tampered component.
fun copyVerified(source: File, target: File, expectedDigest: String) {
    verifyDigestOrThrow(source, expectedDigest)
    source.copyTo(target, overwrite = true)
    target.setExecutable(true, false)
}

// Per platform: fetch and verify the EasyTier v2.6.4 executables into the
// build cache. A local `CollabLite/easytier/<platform>/` provisioning
// directory (git-ignored) short-circuits the download for offline builds;
// otherwise the pinned official archive is downloaded, verified against the
// pinned archive digest, extracted and verified per executable.
val prepareEasyTierTasks: Map<String, TaskProvider<Task>> = collabLitePlatforms.associate { platform ->
    val cacheDir = collabLiteEasyTierCache.map { it.dir(platform.name) }
    val provisioningDir = layout.projectDirectory.dir("easytier/${platform.name}")

    platform.name to tasks.register<Task>("prepareEasyTier-${platform.name}") {
        group = "collablite distribution"
        description =
            "Fetches and SHA-256 verifies the EasyTier v$EASYTIER_VERSION executables for ${platform.name} into the build cache"

        outputs.files(
            cacheDir.map { it.file(platform.coreFile) },
            cacheDir.map { it.file(platform.cliFile) },
        )

        doLast {
            val target = cacheDir.get().asFile
            target.mkdirs()

            // 1. The local provisioning directory short-circuits the network.
            if (provisioningDir.file(platform.coreFile).asFile.isFile &&
                provisioningDir.file(platform.cliFile).asFile.isFile
            ) {
                copyVerified(provisioningDir.file(platform.coreFile).asFile, File(target, platform.coreFile), platform.coreDigest)
                copyVerified(provisioningDir.file(platform.cliFile).asFile, File(target, platform.cliFile), platform.cliDigest)
                return@doLast
            }

            // 2. Download, verify and extract the pinned release archive.
            val archive = File(target, "easytier-download.zip.tmp")
            try {
                downloadEasyTier(platform, archive, logger)
                verifyDigestOrThrow(archive, platform.archiveDigest)
                ZipFile(archive).use { zip ->
                    extractVerifiedEntry(zip, platform.coreFile, platform.coreDigest, File(target, platform.coreFile))
                    extractVerifiedEntry(zip, platform.cliFile, platform.cliDigest, File(target, platform.cliFile))
                }
            } finally {
                archive.delete()
            }
        }
    }
}

/// The Windows launcher script: runs the bundled jlink runtime from the
/// package root. Written with CRLF line endings for `cmd`.
val WINDOWS_LAUNCHER = """
@echo off
rem CollabLite launcher: runs the bundled jlink runtime.
setlocal
set "DIR=%~dp0"
"%DIR%runtime\bin\java.exe" -jar "%DIR%lib\collablite.jar" %*
""".trimIndent()

/// The macOS/Linux launcher script: runs the bundled jlink runtime from the
/// package root.
val UNIX_LAUNCHER = """
#!/bin/sh
# CollabLite launcher: runs the bundled jlink runtime.
DIR=$(CDPATH= cd -- "$(dirname -- "${'$'}0")" && pwd)
exec "${'$'}DIR/runtime/bin/java" -jar "${'$'}DIR/lib/collablite.jar" "${'$'}@"
""".trimIndent()

/// Produces the minimal jlink runtime image of [collabLiteModules] for the
/// platform: a native build uses the running JVM's own jlink; a cross build
/// points the host jlink at the target JDK's `jmods` directory.
fun runJlink(platform: CollabLitePlatform, targetJdkHome: String?, imageDir: File, logger: org.gradle.api.logging.Logger) {
    if (!hostJlinkBinary.isFile) {
        throw GradleException("jlink not found at $hostJlinkBinary; a full JDK is required to package CollabLite")
    }
    // jlink requires the output directory to not exist and creates it itself.
    imageDir.deleteRecursively()
    val command = mutableListOf(
        hostJlinkBinary.absolutePath,
        "--add-modules", collabLiteModules.joinToString(","),
        "--strip-debug",
        "--no-header-files",
        "--no-man-pages",
        "--compress", "2",
        "--output", imageDir.absolutePath,
    )
    if (targetJdkHome != null && currentJvmPlatform != platform.name) {
        command += listOf("--module-path", File(targetJdkHome, "jmods").absolutePath)
    }
    logger.lifecycle("Running jlink for {}", platform.name)
    val process = ProcessBuilder(command).redirectErrorStream(true).start()
    val output = process.inputStream.bufferedReader().readText()
    val exitCode = process.waitFor()
    if (exitCode != 0) {
        throw GradleException("jlink failed for ${platform.name} (exit $exitCode): $output")
    }
}

// Per platform: assemble the self-contained distribution zip. The package
// layout keeps the EasyTier executables at the package root next to the
// `runtime/` image, so `NetworkJoiner` finds them through its
// `java.home`-parent candidate without any path configuration:
//
//     collablite/
//       collablite.bat | collablite.sh
//       easytier-core[.exe]
//       easytier-cli[.exe]
//       lib/collablite.jar
//       runtime/            (the jlink image; java.home of the launch)
val packageCollabLiteTasks: List<Task> = collabLitePlatforms.map { platform ->
    val prepareTask = prepareEasyTierTasks.getValue(platform.name)
    val cacheDir = collabLiteEasyTierCache.map { it.dir(platform.name) }
    val imageDir = layout.buildDirectory.dir("jlink-image/${platform.name}")
    val stageDir = layout.buildDirectory.dir("stage/${platform.name}")
    val distributionDir = layout.buildDirectory.dir("distribution")
    // Resolved at configuration time so the execution-time predicate never
    // touches project state.
    val targetJdkHome = providers.gradleProperty("collabLiteJdk.${platform.name}").orNull
    val isWindowsPackage = platform.name.startsWith("windows")
    val zipName = "collablite-${project.version}-${platform.name}.zip"

    tasks.register<Zip>("packageCollabLite-${platform.name}") {
        group = "collablite distribution"
        description =
            "Assembles $zipName with its jlink runtime, embedded EasyTier v$EASYTIER_VERSION and SHA-256 sidecar"

        dependsOn(tasks.jar)
        dependsOn(prepareTask)

        archiveFileName.set(zipName)
        destinationDirectory.set(distributionDir)

        // Up-to-date wiring: rebuild when the jar, the verified EasyTier
        // executables or the launcher scripts change.
        inputs.file(jarPath)
        inputs.property("collabLiteModules", collabLiteModules.joinToString(","))
        inputs.property("collabLiteLauncherScripts", if (isWindowsPackage) WINDOWS_LAUNCHER else UNIX_LAUNCHER)
        inputs.files(
            cacheDir.map { it.file(platform.coreFile) },
            cacheDir.map { it.file(platform.cliFile) },
        )
        outputs.file(distributionDir.map { it.file("$zipName.sha256") })

        // A jlink image can only be produced for the running JVM's platform
        // unless a target JDK is provided; every other platform skips with
        // an explanation instead of failing, so the aggregate entry point
        // stays runnable on every machine while the release pipeline builds
        // each package on its matching leg.
        onlyIf {
            if (currentJvmPlatform == platform.name ||
                (targetJdkHome != null && File(targetJdkHome, "jmods").isDirectory)
            ) {
                true
            } else {
                it.logger.lifecycle(
                    "Skipping CollabLite ${platform.name}: it requires a ${platform.name} JVM " +
                        "(or -PcollabLiteJdk.${platform.name}=<jdk home>); " +
                        "the release pipeline builds it on its matching leg"
                )
                false
            }
        }

        doFirst {
            // Defensive re-verification of the embedded components: the
            // prepare task verified the cache, this guards against manual
            // tampering in between, mirroring the main application's
            // offline jars.
            verifyDigestOrThrow(cacheDir.get().file(platform.coreFile).asFile, platform.coreDigest)
            verifyDigestOrThrow(cacheDir.get().file(platform.cliFile).asFile, platform.cliDigest)

            runJlink(platform, targetJdkHome, imageDir.get().asFile, logger)

            val stage = stageDir.get().asFile
            stage.deleteRecursively()
            stage.mkdirs()
            if (isWindowsPackage) {
                File(stage, "collablite.bat").writeText(
                    WINDOWS_LAUNCHER.replace("\n", "\r\n"), Charsets.UTF_8
                )
            } else {
                val script = File(stage, "collablite.sh")
                script.writeText(UNIX_LAUNCHER, Charsets.UTF_8)
                script.setExecutable(true, false)
            }
        }

        into("collablite") {
            from(cacheDir) {
                include(platform.coreFile, platform.cliFile)
            }
            from(stageDir)
            from(jarPath) {
                rename { "collablite.jar" }
                into("lib")
            }
            from(imageDir) {
                into("runtime")
            }
        }

        // Unix executable bits inside the zip: the launcher script, the
        // EasyTier executables and the runtime launchers must stay runnable
        // after extraction on macOS/Linux.
        filesMatching("collablite/collablite.sh") { permissions { unix("rwxr-xr-x") } }
        filesMatching("collablite/easytier-*") { permissions { unix("rwxr-xr-x") } }
        filesMatching("collablite/runtime/bin/**") { permissions { unix("rwxr-xr-x") } }

        doLast {
            val zip = archiveFile.get().asFile
            val size = zip.length()
            if (size > COLLAB_LITE_MAX_PACKAGE_BYTES) {
                throw GradleException(
                    "CollabLite package ${zip.name} is $size bytes, exceeding the " +
                        "$COLLAB_LITE_MAX_PACKAGE_BYTES-byte (50 MB) budget (FR-042)"
                )
            }
            File(zip.parentFile, "${zip.name}.sha256").writeText(sha256Of(zip) + "\n")
            logger.lifecycle("CollabLite package {} ({} bytes, SHA-256 sidecar written)", zip.name, size)
        }
    }.get()
}

// Aggregate entry point: `gradlew :CollabLite:packageCollabLite` builds
// every package the current machine can produce (the native platform plus
// the cross-targets with a provided `collabLiteJdk.<platform>` JDK); the
// release pipeline builds the remaining packages on their matching legs.
tasks.register("packageCollabLite") {
    group = "collablite distribution"
    description = "Assembles the CollabLite zip + SHA-256 packages for ${collabLitePlatforms.size} platforms"

    dependsOn(packageCollabLiteTasks)
}
