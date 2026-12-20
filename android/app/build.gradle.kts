import com.google.firebase.crashlytics.buildtools.gradle.CrashlyticsExtension
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.gms.google-services")
    id("com.google.firebase.crashlytics")
}

val uploadKeystoreProps =
    Properties().apply {
        val f = file("../../secrets/upload-keystore.properties")
        if (f.exists()) f.inputStream().use { load(it) }
    }

// Pinned debug key (gitignored, in secrets/). Without it AGP mints a throwaway key per
// machine, so every fresh build changes signature and `adb install -r` fails with
// INSTALL_FAILED_UPDATE_INCOMPATIBLE — an uninstall plus app-data wipe per build.
// Absent (CI, fresh clone) simply falls back to AGP's generated debug key.
val debugKeystoreProps =
    Properties().apply {
        val f = file("../../secrets/debug-keystore.properties")
        if (f.exists()) f.inputStream().use { load(it) }
    }

// Build configuration secrets (cloud endpoints, client ids, keys). Values are
// never committed: they come from secrets/build.properties locally, from
// -P<KEY>= / environment in CI, where GitHub repository secrets are exposed.
val buildSecrets =
    Properties().apply {
        val f = file("../../secrets/build.properties")
        if (f.exists()) f.inputStream().use { load(it) }
    }

fun secret(key: String): String =
    providers.gradleProperty(key).orNull
        ?: System.getenv(key)
        ?: buildSecrets.getProperty(key)
        ?: error("Missing build secret '$key'. Provide it via secrets/build.properties, -P$key, or env $key.")

// Site API tokens a build may legitimately lack: an empty value leaves that source signed
// out instead of failing the build, unlike the required cloud endpoints above.
fun optionalSecret(key: String): String =
    providers.gradleProperty(key).orNull
        ?: System.getenv(key)
        ?: buildSecrets.getProperty(key)
        ?: ""

fun ktLiteral(v: String): String = "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""

// google-services.json is kept out of the repo (in secrets/). Copy it into the
// module directory where the google-services plugin expects it.
val copyFirebaseConfig =
    tasks.register("copyFirebaseConfig") {
        val src = rootDir.resolve("../secrets/google-services.json")
        val dst = layout.projectDirectory.file("google-services.json").asFile
        inputs.file(src)
        outputs.file(dst)
        doLast {
            src.copyTo(dst, overwrite = true)
        }
    }
tasks.matching { it.name.endsWith("GoogleServices") }.configureEach {
    dependsOn(copyFirebaseConfig)
}
tasks.matching { it.name.startsWith("generate") && it.name.endsWith("Resources") }.configureEach {
    dependsOn(copyFirebaseConfig)
}
tasks.matching { it.name.startsWith("merge") }.configureEach {
    dependsOn(copyFirebaseConfig)
}
tasks.named("preBuild").configure { dependsOn(copyFirebaseConfig) }

android {
    namespace = "world.yemyat.slicepilot"
    compileSdk = 36
    ndkVersion = "27.0.12077973"

    signingConfigs {
        if (debugKeystoreProps.isNotEmpty()) {
            getByName("debug") {
                storeFile = file(debugKeystoreProps.getProperty("storeFile"))
                storePassword = debugKeystoreProps.getProperty("storePassword")
                keyAlias = debugKeystoreProps.getProperty("keyAlias")
                keyPassword = debugKeystoreProps.getProperty("keyPassword")
            }
        }
        create("release") {
            if (uploadKeystoreProps.isNotEmpty()) {
                storeFile = file(uploadKeystoreProps.getProperty("storeFile"))
                storePassword = uploadKeystoreProps.getProperty("storePassword")
                keyAlias = uploadKeystoreProps.getProperty("keyAlias")
                keyPassword = uploadKeystoreProps.getProperty("keyPassword")
            }
        }
    }

    defaultConfig {
        applicationId = "world.yemyat.slicepilot"
        minSdk = 28
        targetSdk = 36
        versionCode = 93
        versionName = "1.22.1-android"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        buildConfigField("String", "CLOUD_GATEWAY_GLOBAL", ktLiteral(secret("CLOUD_GATEWAY_GLOBAL")))
        buildConfigField("String", "CLOUD_GATEWAY_CHINA", ktLiteral(secret("CLOUD_GATEWAY_CHINA")))
        buildConfigField("String", "CLOUD_LOGIN_URL_GLOBAL", ktLiteral(secret("CLOUD_LOGIN_URL_GLOBAL")))
        buildConfigField("String", "CLOUD_LOGIN_URL_CHINA", ktLiteral(secret("CLOUD_LOGIN_URL_CHINA")))
        buildConfigField("String", "CLOUD_COOKIE_DOMAINS", ktLiteral(secret("CLOUD_COOKIE_DOMAINS")))
        buildConfigField("String", "CLOUD_OAUTH_CLIENT_ID", ktLiteral(secret("CLOUD_OAUTH_CLIENT_ID")))
        buildConfigField("String", "AGORA_APP_ID", ktLiteral(secret("AGORA_APP_ID")))
        // Prusa Account OAuth (Printables sign-in, repo/PrintablesAuth). Empty client id means the app
        // has no OAuth client of its own yet and keeps the sign-in form off Printables.
        buildConfigField(
            "String",
            "PRINTABLES_OAUTH_CLIENT_ID",
            ktLiteral(optionalSecret("PRINTABLES_OAUTH_CLIENT_ID")),
        )
        buildConfigField(
            "String",
            "PRINTABLES_OAUTH_REDIRECT_URI",
            ktLiteral(optionalSecret("PRINTABLES_OAUTH_REDIRECT_URI")),
        )
        // The browser sign-in comes back on the redirect registered for the client id, so the manifest
        // listens on that redirect's scheme/host. Without one configured it repeats the app's own
        // scheme, which the existing callback filter already covers.
        val printablesRedirect = optionalSecret("PRINTABLES_OAUTH_REDIRECT_URI")
        manifestPlaceholders["printablesRedirectScheme"] =
            printablesRedirect.substringBefore("://", "").ifBlank { "world.yemyat.slicepilot" }
        manifestPlaceholders["printablesRedirectHost"] =
            printablesRedirect.substringAfter("://", "").substringBefore('/').substringBefore('?').ifBlank { "oauth" }
        buildConfigField(
            "String",
            "THINGIVERSE_TOKEN",
            ktLiteral(optionalSecret("THINGIVERSE_TOKEN")),
        )
        buildConfigField(
            "String",
            "BAMBU_LOGIN_AES_KEY",
            ktLiteral(optionalSecret("BAMBU_LOGIN_AES_KEY")),
        )
        buildConfigField(
            "String",
            "BAMBU_LOGIN_AES_KEY_ALT",
            ktLiteral(optionalSecret("BAMBU_LOGIN_AES_KEY_ALT")),
        )
        buildConfigField(
            "String",
            "BAMBU_LOGIN_AES_IV",
            ktLiteral(optionalSecret("BAMBU_LOGIN_AES_IV")),
        )

        ndk {
            abiFilters += "arm64-v8a"
        }
        externalNativeBuild {
            cmake {
                arguments(
                    "-DANDROID_STL=c++_static",
                    "-DANDROID_PLATFORM=android-28",
                    "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON",
                    "-DCMAKE_POLICY_VERSION_MINIMUM=3.5",
                    "-DELEGOO_GLOBAL_IOT_URL=${secret("CLOUD_GATEWAY_GLOBAL")}",
                    "-DELEGOO_CHINA_IOT_URL=${secret("CLOUD_GATEWAY_CHINA")}",
                    "-DELEGOO_GLOBAL_LOGIN_URL=${secret("CLOUD_LOGIN_URL_GLOBAL")}",
                    "-DELEGOO_CHINA_LOGIN_URL=${secret("CLOUD_LOGIN_URL_CHINA")}",
                )
                cppFlags("-std=c++17", "-DNDEBUG")
            }
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    externalNativeBuild {
        cmake {
            path = file("../core/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            configure<CrashlyticsExtension> {
                nativeSymbolUploadEnabled = true
            }
            signingConfig =
                if (uploadKeystoreProps.isNotEmpty()) {
                    signingConfigs.getByName("release")
                } else {
                    signingConfigs.getByName("debug")
                }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    androidResources {
        generateLocaleConfig = true
        localeFilters += listOf("en", "de", "fr", "es", "it", "ru")
    }
    packaging {
        // full-sdk (RTC) and rtm-sdk both ship the Agora Shared Library; RTC's is newer.
        jniLibs.pickFirsts += "**/libaosl.so"
        // Printer camera viewing needs the core RTC stack only — drop the unused
        // Agora AI/codec extension libraries (smaller bundle, smaller attack
        // surface; they load on demand only when a feature is enabled).
        jniLibs.excludes +=
            setOf(
                "lib/**/libagora_ai_echo_cancellation_extension.so",
                "lib/**/libagora_ai_echo_cancellation_ll_extension.so",
                "lib/**/libagora_ai_noise_suppression_extension.so",
                "lib/**/libagora_ai_noise_suppression_ll_extension.so",
                "lib/**/libagora_audio_beauty_extension.so",
                "lib/**/libagora_clear_vision_extension.so",
                "lib/**/libagora_content_inspect_extension.so",
                "lib/**/libagora_face_capture_extension.so",
                "lib/**/libagora_face_detection_extension.so",
                "lib/**/libagora_lip_sync_extension.so",
                "lib/**/libagora_screen_capture_extension.so",
                "lib/**/libagora_segmentation_extension.so",
                "lib/**/libagora_spatial_audio_extension.so",
                "lib/**/libagora_video_av1_decoder_extension.so",
                "lib/**/libagora_video_av1_encoder_extension.so",
                "lib/**/libagora_video_quality_analyzer_extension.so",
            )
        resources {
            excludes +=
                setOf(
                    "META-INF/INDEX.LIST",
                    "META-INF/*.kotlin_module",
                    "META-INF/DEPENDENCIES",
                    "META-INF/LICENSE*",
                    "META-INF/NOTICE*",
                    "META-INF/io.netty.versions.properties",
                )
        }
        jniLibs {
            useLegacyPackaging = false
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":cloud-auth"))
    implementation(platform("androidx.compose:compose-bom:2025.04.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.fragment:fragment-ktx:1.6.2")
    implementation("androidx.core:core-ktx:1.18.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.4")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.1")
    implementation("androidx.browser:browser:1.8.0")
    // Printer pairing: the Elegoo printer shows a QR (its pairing code) on the panel, and
    // Matrix scans it — CameraX drives the preview, ML Kit decodes the frame.
    //
    // 1.4.2, not 1.3.4, for the Android 16 KB page-size requirement: 1.3.4 shipped
    // jni/arm64-v8a/libimage_processing_util_jni.so with ELF p_align 0x1000 (4 KB), which was the
    // only non-compliant library left in the APK once our own NDK r27 build and Agora 4.5.3 were
    // both 0x4000. Play flags the whole app for one such lib; 1.4.x is the first CameraX line
    // built with max-page-size=16384 (verified with readelf on the published AAR).
    implementation("androidx.camera:camera-core:1.4.2")
    implementation("androidx.camera:camera-camera2:1.4.2")
    implementation("androidx.camera:camera-lifecycle:1.4.2")
    implementation("androidx.camera:camera-view:1.4.2")
    implementation("com.google.mlkit:barcode-scanning:17.3.0")
    implementation("com.hivemq:hivemq-mqtt-client:1.3.3")
    implementation("io.netty:netty-codec-http:4.1.99.Final")
    // Co-integrate RTM and RTC on a matching aosl version: rtm-sdk-lite 2.3.0 and
    // full-sdk 4.6.4 both target io.agora.infra:aosl:1.3.5 (previously 2.2.8 targeted
    // aosl 1.3.0 while 4.5.3 pulled aosl 1.3.7, causing libaosl.so MPQ SIGSEGVs).
    implementation("io.agora.rtm:rtm-sdk-lite:2.3.0")
    implementation("io.agora.rtc:full-sdk:4.6.4")
    implementation(platform("com.google.firebase:firebase-bom:33.7.0"))
    implementation("com.google.firebase:firebase-analytics-ktx")
    implementation("com.google.firebase:firebase-config-ktx")
    implementation("com.google.firebase:firebase-crashlytics")
    implementation("com.google.firebase:firebase-crashlytics-ndk")
    implementation("com.google.android.play:app-update:2.1.0")
    implementation("com.google.android.play:app-update-ktx:2.1.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("net.sf.kxml:kxml2:2.3.0")
    androidTestImplementation(platform("androidx.compose:compose-bom:2025.04.01"))
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:rules:1.6.1")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

// Guard against the v1.6.2 R8/JNI regression class (iss:r8-jni-class): every app-package
// type resolved via FindClass(...) in native JNI sources must have an explicit -keep rule
// in proguard-rules.pro before a release build or `./gradlew check` can pass.
val verifyJniKeepRules =
    tasks.register("verifyJniKeepRules") {
        group = "verification"
        description = "Verifies every JNI FindClass target under world/yemyat/ has a matching -keep rule."
        val jniDir =
            listOf(file("../core/jni"), file("../../core/jni"))
                .firstOrNull { it.isDirectory }
                ?: file("../core/jni")
        val proguardFile = file("proguard-rules.pro")
        inputs.dir(jniDir).optional()
        inputs.file(proguardFile)
        doLast {
            val rulesText = proguardFile.readText()
            val findClassRegex = Regex("""FindClass\(\s*"(world/yemyat/[^"]+)"\s*\)""")
            val missing = mutableListOf<String>()
            jniDir
                .walkTopDown()
                .filter { it.isFile && it.extension in setOf("cpp", "cc", "c", "h", "hpp") }
                .forEach { src ->
                    findClassRegex.findAll(src.readText()).forEach { match ->
                        val fqcn = match.groupValues[1].replace('/', '.')
                        val ruleRegex = Regex("""-keep\s+(?:class|interface)\s+${Regex.escape(fqcn)}\b""")
                        if (!ruleRegex.containsMatchIn(rulesText)) {
                            missing += "$fqcn (from ${src.name})"
                        }
                    }
                }
            // Also verify NativeLib and its callback interfaces stay kept
            val required =
                listOf(
                    "world.yemyat.slicepilot.NativeLib",
                    "world.yemyat.slicepilot.NativeLib\$SliceCallback",
                    "world.yemyat.slicepilot.NativeLib\$PreviewCallback",
                )
            required.forEach { fqcn ->
                val ruleRegex = Regex("""-keep\s+(?:class|interface)\s+${Regex.escape(fqcn)}\b""")
                if (!ruleRegex.containsMatchIn(rulesText)) {
                    missing += "$fqcn (required JNI contract)"
                }
            }
            if (missing.isNotEmpty()) {
                throw GradleException(
                    "Missing ProGuard -keep rules for JNI targets:\n" +
                        missing.distinct().joinToString("\n") { "  - $it" },
                )
            }
            logger.lifecycle("verifyJniKeepRules: all JNI FindClass targets are covered in proguard-rules.pro")
        }
    }

tasks.matching { it.name == "check" || it.name == "preReleaseBuild" }.configureEach {
    dependsOn(verifyJniKeepRules)
}

// Guard against R8 stripping JNI/JS/Crashlytics types in release DEX output (AGENTS.md rule:jni-r8-keep).
val verifyReleaseDexKeeps =
    tasks.register("verifyReleaseDexKeeps") {
        group = "verification"
        description = "Verifies JNI, JS bridge, and Crashlytics descriptors survived R8 in release DEX files."
        dependsOn("minifyReleaseWithR8")
        val dexDir = layout.buildDirectory.dir("intermediates/dex/release/minifyReleaseWithR8")
        inputs.dir(dexDir)
        doLast {
            val dexFiles = dexDir.get().asFile.walkTopDown().filter { it.isFile && it.extension == "dex" }.toList()
            if (dexFiles.isEmpty()) {
                throw GradleException("verifyReleaseDexKeeps: no release .dex files found under ${dexDir.get().asFile}")
            }
            val combined =
                dexFiles.joinToString("\n") { f ->
                    String(f.readBytes(), Charsets.ISO_8859_1)
                }
            val requiredTokens =
                listOf(
                    "Lworld/yemyat/slicepilot/NativeLib;",
                    "Lworld/yemyat/slicepilot/NativeLib\$SliceCallback;",
                    "Lworld/yemyat/slicepilot/NativeLib\$PreviewCallback;",
                    "onProgress",
                    "Lworld/yemyat/slicepilot/ui/MakerWorldJsBridge;",
                    "Lworld/yemyat/slicepilot/tracking/CrashlyticsEventTracker\$Companion\$",
                    "Lcom/google/firebase/crashlytics/CrashlyticsRegistrar;",
                    "Lcom/google/mlkit/vision/barcode/internal/BarcodeRegistrar;",
                )
            val missing = requiredTokens.filterNot { combined.contains(it) }
            if (missing.isNotEmpty()) {
                throw GradleException(
                    "verifyReleaseDexKeeps: required symbols missing from release DEX:\n" +
                        missing.joinToString("\n") { "  - $it" },
                )
            }
            logger.lifecycle("verifyReleaseDexKeeps: verified ${requiredTokens.size} symbols across ${dexFiles.size} DEX file(s)")
        }
    }

// Guard against 4 KB ELF page alignment regressions in arm64-v8a native libraries (Android 16 / 16 KB rule).
val verify16KbElfAlignment =
    tasks.register("verify16KbElfAlignment") {
        group = "verification"
        description = "Verifies every merged release arm64-v8a .so has >= 16 KB (0x4000) PT_LOAD alignment."
        dependsOn("mergeReleaseNativeLibs")
        val nativeDir = layout.buildDirectory.dir("intermediates/merged_native_libs/release/mergeReleaseNativeLibs/out/lib/arm64-v8a")
        inputs.dir(nativeDir)
        doLast {
            val soFiles = nativeDir.get().asFile.walkTopDown().filter { it.isFile && it.extension == "so" }.sortedBy { it.name }.toList()
            if (soFiles.isEmpty()) {
                throw GradleException("verify16KbElfAlignment: no arm64-v8a .so files found under ${nativeDir.get().asFile}")
            }
            val failures = mutableListOf<String>()
            soFiles.forEach { so ->
                val bytes = so.readBytes()
                if (bytes.size < 64 || bytes[0] != 0x7f.toByte() || bytes[1] != 'E'.code.toByte() || bytes[2] != 'L'.code.toByte() || bytes[3] != 'F'.code.toByte()) {
                    failures += "${so.name}: not a valid ELF file"
                    return@forEach
                }
                if (bytes[4].toInt() != 2) {
                    failures += "${so.name}: expected ELF64 (class=2), found ${bytes[4].toInt()}"
                    return@forEach
                }
                val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                val phoff = buf.getLong(32).toInt()
                val phentsize = buf.getShort(54).toInt() and 0xFFFF
                val phnum = buf.getShort(56).toInt() and 0xFFFF
                var loadSegments = 0
                for (i in 0 until phnum) {
                    val off = phoff + i * phentsize
                    if (off + 56 > bytes.size) break
                    val pType = buf.getInt(off)
                    if (pType == 1) { // PT_LOAD
                        loadSegments++
                        val pAlign = buf.getLong(off + 48)
                        if (pAlign < 0x4000L || pAlign % 0x4000L != 0L) {
                            failures += "${so.name}: PT_LOAD[$i] p_align=0x${pAlign.toString(16)} (< 0x4000)"
                        }
                    }
                }
                if (loadSegments == 0) {
                    failures += "${so.name}: no PT_LOAD segments found"
                }
            }
            if (failures.isNotEmpty()) {
                throw GradleException(
                    "verify16KbElfAlignment: non-16KB aligned libraries detected:\n" +
                        failures.joinToString("\n") { "  - $it" },
                )
            }
            logger.lifecycle("verify16KbElfAlignment: all ${soFiles.size} arm64-v8a .so libraries are 16 KB aligned")
        }
    }

tasks.matching { it.name == "bundleRelease" || it.name == "assembleRelease" }.configureEach {
    dependsOn(verifyReleaseDexKeeps, verify16KbElfAlignment)
}
