import org.gradle.process.ExecOperations
import javax.inject.Inject
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

val releaseInfo = Properties().apply {
    val manifest = rootProject.layout.projectDirectory.file("../release.properties")
    load(providers.fileContents(manifest).asText.get().reader())
}

abstract class GenerateProtocol @Inject constructor(private val exec: ExecOperations) : DefaultTask() {
    @get:InputFile abstract val schema: RegularFileProperty
    @get:InputFile abstract val compiler: RegularFileProperty
    @get:OutputDirectory abstract val outputDir: DirectoryProperty
    @TaskAction fun generate() {
        outputDir.get().asFile.mkdirs()
        val source = schema.get().asFile
        val relativeOutput = source.parentFile.toPath().relativize(outputDir.get().asFile.toPath()).toString()
        exec.exec {
            workingDir(source.parentFile)
            commandLine(compiler.get().asFile.absolutePath, "--java_out=lite:$relativeOutput", "--proto_path=.", source.name)
        }
    }
}
val generateProtocol = tasks.register<GenerateProtocol>("generateProtocol") {
    schema.set(rootProject.layout.projectDirectory.file("../protocol/monitor.proto"))
    compiler.set(rootProject.layout.projectDirectory.file("../.tools/protoc.exe"))
    outputDir.set(layout.buildDirectory.dir("generated/source/proto"))
}

// Windows aidl emits invalid dependency paths for an absolute Unicode workspace.
// Keep the standard AIDL generator, passing relative paths with native separators.
abstract class GenerateRootIpc @Inject constructor(private val exec: ExecOperations) : DefaultTask() {
    @get:InputDirectory abstract val schemaDir: DirectoryProperty
    @get:InputFile abstract val compiler: RegularFileProperty
    @get:InputFile abstract val framework: RegularFileProperty
    @get:OutputDirectory abstract val outputDir: DirectoryProperty
    @get:Internal abstract val workspace: DirectoryProperty
    @TaskAction fun generate() {
        val root = workspace.get().asFile.toPath()
        val source = schemaDir.get().asFile
        val output = outputDir.get().asFile
        output.mkdirs()
        exec.exec {
            workingDir(root.toFile())
            commandLine(compiler.get().asFile.absolutePath, "--lang=java", "--omit_invocation",
                "-p${framework.get().asFile.absolutePath}",
                "-I${root.relativize(source.toPath())}",
                "-o${root.relativize(output.toPath())}")
            args(source.walkTopDown().filter { it.isFile && it.extension == "aidl" }
                .map { root.relativize(it.toPath()).toString() }.sorted().toList())
        }
    }
}
val generateRootIpc = tasks.register<GenerateRootIpc>("generateRootIpc") {
    val sdk = androidComponents.sdkComponents.sdkDirectory
    schemaDir.set(layout.projectDirectory.dir("src/main/aidl"))
    compiler.set(sdk.map { it.file("build-tools/37.0.0/aidl.exe") })
    framework.set(sdk.map { it.file("platforms/android-37.2/framework.aidl") })
    outputDir.set(layout.buildDirectory.dir("generated/source/rootIpc"))
    workspace.set(rootProject.layout.projectDirectory)
}

// Hidden framework callback's signature only. The jar is compileOnly and must
// never enter the APK; runtime availability is probed by the Root service.
val compileFrameworkStubs = tasks.register<JavaCompile>("compileFrameworkStubs") {
    source(rootProject.fileTree("framework-stubs/src") { include("**/*.java") })
    classpath = files()
    destinationDirectory.set(rootProject.layout.buildDirectory.dir("framework-stubs/classes"))
    options.release.set(17)
}
val frameworkStubJar = tasks.register<Jar>("frameworkStubJar") {
    from(compileFrameworkStubs.flatMap { it.destinationDirectory })
    destinationDirectory.set(rootProject.layout.buildDirectory.dir("framework-stubs"))
    archiveFileName.set("framework-stubs.jar")
}

abstract class BundleProjectLicense : DefaultTask() {
    @get:InputFile abstract val license: RegularFileProperty
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction fun bundle() {
        license.get().asFile.copyTo(outputDir.file("licenses/STARI-GPL-3.0.txt").get().asFile, overwrite = true)
    }
}
val bundleProjectLicense = tasks.register<BundleProjectLicense>("bundleProjectLicense") {
    license.set(rootProject.layout.projectDirectory.file("../LICENSE"))
    outputDir.set(layout.buildDirectory.dir("generated/assets/license"))
}

android {
    namespace = "io.stari.monitor.next"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }
    defaultConfig {
        applicationId = releaseInfo.getProperty("applicationId")
        minSdk = releaseInfo.getProperty("minSdk").toInt()
        targetSdk = 37
        versionCode = releaseInfo.getProperty("versionCode").toInt()
        versionName = releaseInfo.getProperty("versionName")
    }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_21; targetCompatibility = JavaVersion.VERSION_21 }
    buildTypes {
        debug {
            // Exercise release shrinker rules in emulator-only smoke activities.
            isMinifyEnabled = providers.gradleProperty("stari.minifiedSmoke").orNull == "true"
            isDebuggable = !isMinifyEnabled
            if (isMinifyEnabled) proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        release {
            ndk { abiFilters += "arm64-v8a" }
            isMinifyEnabled = true
            isShrinkResources = true
            // The current beta uses the local debug certificate for upgrade compatibility.
            signingConfig = signingConfigs.getByName("debug")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    packaging {
        resources.excludes += setOf("META-INF/AL2.0", "META-INF/LGPL2.1")
        // Cargo already strips the backend. Keep its exact bytes for package verification.
        jniLibs.keepDebugSymbols += "**/libstari_backend.so"
    }
}
kotlin { compilerOptions { jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_21 } }
androidComponents.onVariants { variant ->
    variant.sources.java?.addGeneratedSourceDirectory(generateProtocol, GenerateProtocol::outputDir)
    variant.sources.java?.addGeneratedSourceDirectory(generateRootIpc, GenerateRootIpc::outputDir)
    variant.sources.assets?.addGeneratedSourceDirectory(bundleProjectLicense, BundleProjectLicense::outputDir)
    variant.sources.jniLibs?.addStaticSourceDirectory(layout.buildDirectory.dir("rustJni").get().asFile.absolutePath)
    if (variant.buildType == "debug") variant.sources.jniLibs?.addStaticSourceDirectory(layout.buildDirectory.dir("rustJniDebug").get().asFile.absolutePath)
}

dependencies {
    implementation("androidx.core:core:1.19.1")
    implementation("com.github.topjohnwu.libsu:service:6.0.0")
    compileOnly(files(frameworkStubJar))
    implementation(platform("androidx.compose:compose-bom:2026.11.01"))
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.navigationevent:navigationevent-compose:1.2.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.material3:material3:1.5.0")
    implementation("com.materialkolor:material-kolor:5.0.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    val miuixVersion = "0.9.4"
    implementation("top.yukonga.miuix.kmp:miuix-ui-android:$miuixVersion")
    implementation("top.yukonga.miuix.kmp:miuix-icons-android:$miuixVersion")
    implementation("top.yukonga.miuix.kmp:miuix-preference-android:$miuixVersion")
    implementation("top.yukonga.miuix.kmp:miuix-blur-android:$miuixVersion")
    implementation("top.yukonga.miuix.kmp:miuix-nav-android:$miuixVersion")
    implementation("com.google.protobuf:protobuf-javalite:4.36.2")
    compileOnly("io.github.libxposed:api:102.0.0")
    implementation("io.github.libxposed:service:102.0.0")
    testImplementation("junit:junit:4.13.2")
}
