import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import javax.inject.Inject

// The YouTube plugin's NewPipe engine: a thin adapter over NewPipeExtractor behind the
// stable Engine interface. The plugin bundles it, and `enginePack` also builds it as a
// stand-alone dex pack that the plugin can download ("Update sources") so a new
// NewPipeExtractor works without rebuilding any APK. CI: .github/workflows/yt-engine.yml.
plugins {
    id("com.android.library")
}

val newpipeVersion = (findProperty("newpipeVersion") as String?) ?: "v0.27.1"
val packBuild = ((findProperty("packBuild") as String?) ?: "0").toInt()

android {
    namespace = "com.drivedeck.ytengine"
    compileSdk = 36
    defaultConfig {
        minSdk = 21
        consumerProguardFiles("consumer-rules.pro")
        buildConfigField("String", "NEWPIPE", "\"$newpipeVersion\"")
    }
    buildFeatures { buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("com.github.TeamNewPipe:NewPipeExtractor:$newpipeVersion")
}

/** Dexes the engine and everything it needs into one jar the plugin can load. */
abstract class EnginePack @Inject constructor(private val exec: ExecOperations) : DefaultTask() {
    @get:InputFiles abstract val jars: ConfigurableFileCollection
    @get:InputFiles abstract val classes: ConfigurableFileCollection
    @get:InputFiles abstract val androidJar: ConfigurableFileCollection
    @get:Input abstract val d8: Property<String>
    @get:Input abstract val newpipe: Property<String>
    @get:Input abstract val build: Property<Int>
    @get:OutputDirectory abstract val out: DirectoryProperty

    @TaskAction
    fun pack() {
        val outDir = out.get().asFile.apply { deleteRecursively(); mkdirs() }
        val work = File(temporaryDir, "dex").apply { deleteRecursively(); mkdirs() }
        // Only the engine's own classes (not the library's R or BuildConfig).
        val classJar = File(temporaryDir, "engine-classes.jar")
        ZipOutputStream(classJar.outputStream()).use { zip ->
            for (root in classes.files.filter { it.isDirectory }) root.walkTopDown().filter { it.isFile && it.name.endsWith(".class") }.forEach { f ->
                val name = f.relativeTo(root).invariantSeparatorsPath
                if (!name.startsWith("com/drivedeck/ytengine/")) return@forEach
                if (name.substringAfterLast('/').let { it == "R.class" || it.startsWith("R$") || it == "BuildConfig.class" }) return@forEach
                zip.putNextEntry(ZipEntry(name)); f.inputStream().use { it.copyTo(zip) }; zip.closeEntry()
            }
        }
        val libs = jars.files.filter { it.name.endsWith(".jar") && !it.name.startsWith("kotlin") && !it.name.startsWith("annotations") }
        exec.exec {
            commandLine(listOf(d8.get(), "--release", "--min-api", "26", "--output", work.path) +
                androidJar.files.flatMap { listOf("--lib", it.path) } + classJar.path + libs.map { it.path })
        }
        // Dex files plus the libraries' resources (Rhino's messages…).
        val jar = File(outDir, "yt-engine.jar")
        val seen = HashSet<String>()
        ZipOutputStream(jar.outputStream()).use { zip ->
            work.listFiles()!!.filter { it.name.endsWith(".dex") }.sortedBy { it.name }.forEach { f ->
                zip.putNextEntry(ZipEntry(f.name)); f.inputStream().use { it.copyTo(zip) }; zip.closeEntry(); seen += f.name
            }
            for (lib in libs) ZipFile(lib).use { z ->
                for (e in z.entries()) {
                    if (e.isDirectory || e.name.endsWith(".class") || e.name.startsWith("META-INF/") || e.name == "module-info.class" || !seen.add(e.name)) continue
                    zip.putNextEntry(ZipEntry(e.name)); z.getInputStream(e).use { it.copyTo(zip) }; zip.closeEntry()
                }
            }
        }
        val sha = MessageDigest.getInstance("SHA-256").digest(jar.readBytes()).joinToString("") { "%02x".format(it) }
        File(outDir, "yt-engine.json").writeText(
            """{"api":1,"newpipe":"${newpipe.get()}","build":${build.get()},"class":"com.drivedeck.ytengine.NewPipeEngine","sha256":"$sha","size":${jar.length()}}""" + "\n",
        )
    }
}

tasks.register<EnginePack>("enginePack") {
    // By name: Android creates its compile tasks after this script runs.
    dependsOn("compileReleaseJavaWithJavac")
    classes.from(layout.buildDirectory.dir("intermediates/javac/release/compileReleaseJavaWithJavac/classes"))
    jars.from(configurations.named("releaseRuntimeClasspath").map { cfg ->
        cfg.incoming.artifactView { attributes { attribute(Attribute.of("artifactType", String::class.java), "jar") } }.files
    })
    androidJar.from(androidComponents.sdkComponents.bootClasspath)
    d8.set(androidComponents.sdkComponents.sdkDirectory.map { it.dir("build-tools/${android.buildToolsVersion}").file("d8").asFile.path })
    newpipe.set(newpipeVersion)
    build.set(packBuild)
    out.set(layout.buildDirectory.dir("enginepack"))
}
