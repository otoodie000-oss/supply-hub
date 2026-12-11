plugins {
    id("com.android.application")
}

// The app's interface is the same page as ../volume-booster.html, with the web font bundled for offline use.
abstract class WebAssets : DefaultTask() {
    @get:InputFile abstract val page: RegularFileProperty
    @get:OutputDirectory abstract val out: DirectoryProperty

    @TaskAction
    fun run() {
        var html = page.get().asFile.readText()
        html = html.replace(Regex("""<link rel="preconnect"[^>]*>\s*"""), "")
        html = html.replace(
            Regex("""<link rel="stylesheet" href="https://fonts\.googleapis\.com[^>]*>"""),
            "<style>@font-face{font-family:Archivo;src:url(archivo.woff2) format(\"woff2\");font-weight:400 900;font-stretch:62% 125%}</style>"
        )
        check(!html.contains("fonts.googleapis.com")) { "Font link was not replaced" }
        out.get().asFile.mkdirs()
        out.get().file("index.html").asFile.writeText(html)
    }
}

val webAssets = tasks.register<WebAssets>("webAssets") {
    page.set(rootProject.layout.projectDirectory.file("../volume-booster.html"))
    out.set(layout.buildDirectory.dir("generated/webAssets"))
}

android {
    namespace = "com.supplyhub.volumebooster"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.supplyhub.volumebooster"
        minSdk = 26
        targetSdk = 35
        versionCode = 2
        versionName = "1.0.1"
        // On-device checks use Android's built-in runner, so they need no extra libraries.
        testInstrumentationRunner = "android.test.InstrumentationTestRunner"
    }
    useLibrary("android.test.runner")
    useLibrary("android.test.base")

    // Release signing: set VB_KEYSTORE and VB_KEYSTORE_PASSWORD. Without them the release build uses the debug key.
    val keystore = System.getenv("VB_KEYSTORE")
    signingConfigs {
        if (keystore != null) {
            create("sideload") {
                storeFile = file(keystore)
                storePassword = System.getenv("VB_KEYSTORE_PASSWORD")
                keyAlias = "volumebooster"
                keyPassword = System.getenv("VB_KEYSTORE_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("sideload") ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        abortOnError = true
        checkReleaseBuilds = true
    }
}

androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(webAssets, WebAssets::out)
    }
}
