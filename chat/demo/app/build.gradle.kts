import java.security.KeyStore
import java.security.MessageDigest
import groovy.json.JsonSlurper
import com.android.build.api.instrumentation.AsmClassVisitorFactory
import com.android.build.api.instrumentation.ClassContext
import com.android.build.api.instrumentation.ClassData
import com.android.build.api.instrumentation.FramesComputationMode
import com.android.build.api.instrumentation.InstrumentationParameters
import com.android.build.api.instrumentation.InstrumentationScope
import org.objectweb.asm.ClassVisitor

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Tuxing is the default home; a distributor can explicitly opt out at build time.
val homeEnabled = (findProperty("XINGDUN_HOME_ENABLED") as String?
    ?: System.getenv("XINGDUN_HOME_ENABLED") ?: "true").let {
    require(it == "true" || it == "false") { "XINGDUN_HOME_ENABLED must be true or false." }
    it.toBoolean()
}

// Offline push test/release builds opt in with -PXINGDUN_OFFLINE_PUSH_ENABLED=true.
val offlinePushEnabled = (findProperty("XINGDUN_OFFLINE_PUSH_ENABLED") as String?
    ?: System.getenv("XINGDUN_OFFLINE_PUSH_ENABLED") ?: "false").let {
    require(it == "true" || it == "false") { "XINGDUN_OFFLINE_PUSH_ENABLED must be true or false." }
    it.toBoolean()
}

val clientReleaseChannel = (findProperty("XINGDUN_RELEASE_CHANNEL") as String? ?: System.getenv("XINGDUN_RELEASE_CHANNEL")) ?: "universal"
// Each store channel includes its vendor bridge and the existing Huawei fallback.
val dedicatedXiaomiPushEnabled = offlinePushEnabled && clientReleaseChannel == "xiaomi"
val dedicatedOPPOPushEnabled = offlinePushEnabled && clientReleaseChannel == "oppo"
val dedicatedVivoPushEnabled = offlinePushEnabled && clientReleaseChannel == "vivo"
val dedicatedHonorPushEnabled = offlinePushEnabled && clientReleaseChannel == "honor"
val otherVendorPushEnabled = offlinePushEnabled && clientReleaseChannel !in setOf("huawei", "xiaomi", "vivo", "oppo", "honor")

// TIMPush 9.0.7652 bundles vendor JARs missing stack map frames. Rebuild only
// their frames, leaving method instructions and the original AARs intact.
abstract class PushSdkFrames : AsmClassVisitorFactory<InstrumentationParameters.None> {
    override fun isInstrumentable(classData: ClassData): Boolean = with(classData.className) {
        startsWith("com.vivo.push.") || startsWith("com.vivo.vms.") ||
            startsWith("com.xiaomi.push.") || startsWith("com.xiaomi.mipush.") ||
            startsWith("com.xiaomi.clientreport.") || startsWith("com.xiaomi.channel.commonutils.") ||
            startsWith("com.heytap.mcssdk.") || startsWith("com.heytap.msp.push.") ||
            startsWith("com.mcs.aidl.")
    }

    override fun createClassVisitor(classContext: ClassContext, nextClassVisitor: ClassVisitor): ClassVisitor =
        object : ClassVisitor(instrumentationContext.apiVersion.get(), nextClassVisitor) {}
}

if (dedicatedVivoPushEnabled || dedicatedXiaomiPushEnabled || dedicatedOPPOPushEnabled || otherVendorPushEnabled) {
    androidComponents.onVariants(androidComponents.selector().withBuildType("release")) { variant ->
        variant.instrumentation.transformClassesWith(PushSdkFrames::class.java, InstrumentationScope.ALL) {}
        variant.instrumentation.setAsmFramesComputationMode(
            FramesComputationMode.COMPUTE_FRAMES_FOR_INSTRUMENTED_CLASSES
        )
    }
}

val releaseApplicationId = "com.xuyinfang.app"
val pushConfigFile = file("src/main/assets/timpush-configs.json")
val pushConfiguration = if (offlinePushEnabled && pushConfigFile.isFile) {
    JsonSlurper().parse(pushConfigFile) as? Map<*, *>
} else null
val packagePushConfiguration = pushConfiguration?.get(releaseApplicationId) as? Map<*, *>
val pushPlaceholders = packagePushConfiguration?.get("manifestPlaceholders") as? Map<*, *>

if (offlinePushEnabled && file("agconnect-services.json").isFile) {
    apply(plugin = "com.huawei.agconnect")
}
if ((dedicatedHonorPushEnabled || otherVendorPushEnabled) && file("mcs-services.json").isFile) {
    apply(plugin = "com.hihonor.mcs.asplugin")
}

val appVersionCode = (findProperty("VERSION_CODE") as String?
    ?: System.getenv("VERSION_CODE"))?.toIntOrNull() ?: 1
val appVersionName = (findProperty("VERSION_NAME") as String?
    ?: System.getenv("VERSION_NAME")) ?: "1.0.0"
val apiBaseUrl = (findProperty("XINGDUN_API_BASE_URL") as String?
    ?: System.getenv("XINGDUN_API_BASE_URL")) ?: "https://api.xuyinfang365.bid/prod/im/v1"
val honorAppId = (findProperty("HONOR_APPID") as String?
    ?: System.getenv("HONOR_APPID") ?: pushPlaceholders?.get("HONOR_APPID")?.toString()).orEmpty()
val vivoAppId = (findProperty("VIVO_APPID") as String?
    ?: System.getenv("VIVO_APPID") ?: pushPlaceholders?.get("VIVO_APPID")?.toString()).orEmpty()
val vivoAppKey = (findProperty("VIVO_APPKEY") as String?
    ?: System.getenv("VIVO_APPKEY") ?: pushPlaceholders?.get("VIVO_APPKEY")?.toString()).orEmpty()
val releaseStorePath = System.getenv("XINGDUN_RELEASE_STORE_FILE").orEmpty()
val releaseStorePassword = System.getenv("XINGDUN_RELEASE_STORE_PASSWORD").orEmpty()
val releaseKeyAlias = System.getenv("XINGDUN_RELEASE_KEY_ALIAS").orEmpty()
val releaseKeyPassword = System.getenv("XINGDUN_RELEASE_KEY_PASSWORD").orEmpty()
val releaseSigningReady = listOf(
    releaseStorePath,
    releaseStorePassword,
    releaseKeyAlias,
    releaseKeyPassword
).all(String::isNotBlank)
val debugUseReleaseSigning = (findProperty("XINGDUN_DEBUG_USE_RELEASE_SIGNING") as String?
    ?: System.getenv("XINGDUN_DEBUG_USE_RELEASE_SIGNING") ?: "false").let {
    require(it == "true" || it == "false") { "XINGDUN_DEBUG_USE_RELEASE_SIGNING must be true or false." }
    it.toBoolean()
}

// Merge only push declarations into the main manifest; keep the existing debug overlay intact.
val offlinePushManifest = layout.buildDirectory.file("generated/offlinePush/AndroidManifest.xml")
val generateOfflinePushManifest by tasks.registering {
    val mainManifest = file("src/main/AndroidManifest.xml")
    val pushManifests = listOf(file("src/offlinePush/AndroidManifest.xml")) +
        (if (otherVendorPushEnabled) listOf(file("src/offlinePushOther/AndroidManifest.xml")) else emptyList()) +
        (if (dedicatedHonorPushEnabled) listOf(file("src/offlinePushHonor/AndroidManifest.xml")) else emptyList()) +
        (if (dedicatedXiaomiPushEnabled) listOf(file("src/offlinePushXiaomi/AndroidManifest.xml")) else emptyList()) +
        (if (dedicatedOPPOPushEnabled) listOf(file("src/offlinePushOPPO/AndroidManifest.xml")) else emptyList()) +
        (if (dedicatedVivoPushEnabled) listOf(file("src/offlinePushVivo/AndroidManifest.xml")) else emptyList())
    inputs.files(mainManifest, pushManifests)
    outputs.file(offlinePushManifest)
    doLast {
        val pushDeclarations = pushManifests.joinToString("\n") {
            it.readText().substringAfter("<application>").substringBefore("</application>")
        }
        val output = offlinePushManifest.get().asFile
        output.parentFile.mkdirs()
        output.writeText(mainManifest.readText().replace("</application>", "$pushDeclarations\n    </application>"))
    }
}

val clientAppCode = (findProperty("XINGDUN_APP_CODE") as String? ?: System.getenv("XINGDUN_APP_CODE")) ?: "xuyinfang"
require(Regex("^[a-z][a-z0-9_-]{0,31}$").matches(clientAppCode)) { "Invalid XINGDUN_APP_CODE" }
require(Regex("^[a-z][a-z0-9_-]{0,31}$").matches(clientReleaseChannel)) { "Invalid XINGDUN_RELEASE_CHANNEL" }

android {
    sourceSets.getByName("main").java.srcDir(
        if (offlinePushEnabled) "src/offlinePush/java" else "src/noOfflinePush/java"
    )
    if (offlinePushEnabled) {
        sourceSets.getByName("main").manifest.srcFile(offlinePushManifest.get().asFile)
        if (otherVendorPushEnabled) {
            sourceSets.getByName("main").java.srcDir("src/offlinePushOther/java")
        }
        if (dedicatedXiaomiPushEnabled) {
            sourceSets.getByName("main").java.srcDir("src/offlinePushXiaomi/java")
        }
        if (dedicatedOPPOPushEnabled) {
            sourceSets.getByName("main").java.srcDir("src/offlinePushOPPO/java")
        }
        if (dedicatedVivoPushEnabled) {
            sourceSets.getByName("main").java.srcDir("src/offlinePushVivo/java")
        }
        if (dedicatedHonorPushEnabled) {
            sourceSets.getByName("main").java.srcDir("src/offlinePushHonor/java")
        }
    } else {
        androidResources.ignoreAssetsPatterns.add("!timpush-configs.json")
    }
    val xiaomiPayloadSource = if (dedicatedXiaomiPushEnabled || otherVendorPushEnabled) "xiaomiPayload" else "noXiaomiPayload"
    sourceSets.getByName("main").java.srcDir("src/$xiaomiPayloadSource/java")
    namespace = "io.trtc.tuikit.chat.app"
    compileSdk = 36
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = releaseApplicationId
        minSdk = 23
        targetSdk = 36
        versionCode = appVersionCode
        versionName = appVersionName
        buildConfigField("boolean", "XINGDUN_HOME_ENABLED", homeEnabled.toString())
        buildConfigField("String", "XINGDUN_API_BASE_URL", "\"$apiBaseUrl\"")
        buildConfigField("String", "XINGDUN_ENVIRONMENT", "\"prod\"")
        buildConfigField("String", "XINGDUN_APP_CODE", "\"$clientAppCode\"")
        buildConfigField("String", "XINGDUN_RELEASE_CHANNEL", "\"$clientReleaseChannel\"")
        // Vendor manifests require these placeholders. Unconfigured debug builds use non-routable
        // values; push-enabled release builds are blocked by verifyReleaseConfiguration.
        val groupCallPilot = providers.environmentVariable("XINGDUN_GROUP_CALL_PILOT").orNull.orEmpty()
        require(groupCallPilot.matches(Regex("[A-Za-z0-9@#_,.-]*"))) { "Invalid group call pilot" }
        buildConfigField("String", "XINGDUN_GROUP_CALL_PILOT", "\"$groupCallPilot\"")
        manifestPlaceholders["XINGDUN_RELEASE_CHANNEL"] = clientReleaseChannel
        manifestPlaceholders["HONOR_APPID"] = honorAppId.ifBlank { "0" }
        manifestPlaceholders["VIVO_APPID"] = vivoAppId.ifBlank { "0" }
        manifestPlaceholders["VIVO_APPKEY"] = vivoAppKey.ifBlank { "0" }

        testInstrumentationRunner = "io.trtc.tuikit.chat.demo.review.HuaweiReviewInstrumentation"
    }

    signingConfigs {
        if (releaseSigningReady) {
            create("release") {
                storeFile = file(releaseStorePath)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        debug {
            if (providers.gradleProperty("XINGDUN_API_QA").orNull == "true") {
                check(!debugUseReleaseSigning && !offlinePushEnabled) { "API QA requires isolated debug signing without vendor push" }
                applicationIdSuffix = ".apiqa"
            }
            // Authorized push test APKs retain the production application identity and signature.
            if (debugUseReleaseSigning) {
                check(releaseSigningReady && file(releaseStorePath).isFile) {
                    "Signed debug tests require complete XINGDUN_RELEASE signing configuration."
                }
                signingConfig = signingConfigs.getByName("release")
            }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            if (offlinePushEnabled) {
                // Restore both bridges' consumer rules except for global -ignorewarnings.
                optimization.keepRules { ignoreFrom("com.tencent.timpush:huawei:9.0.7652") }
                proguardFiles("timpush-huawei.pro")
                if (dedicatedHonorPushEnabled || otherVendorPushEnabled) {
                    optimization.keepRules { ignoreFrom("com.tencent.timpush:honor:9.0.7652") }
                    proguardFiles("timpush-honor.pro")
                }
            }
            if (releaseSigningReady) {
                signingConfig = signingConfigs.getByName("release")
            }
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    buildFeatures {
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

val verifyReleaseConfiguration by tasks.registering {
    group = "verification"
    description = "Verifies release signing and, when enabled, offline push configuration."
    doLast {
        check(releaseSigningReady && file(releaseStorePath).isFile) {
            "Release signing requires XINGDUN_RELEASE_STORE_FILE, XINGDUN_RELEASE_STORE_PASSWORD, " +
                "XINGDUN_RELEASE_KEY_ALIAS and XINGDUN_RELEASE_KEY_PASSWORD."
        }
        // The package was filed with this existing certificate. Reject accidental key changes.
        val releaseKeyStore = KeyStore.getInstance("PKCS12")
        file(releaseStorePath).inputStream().use {
            releaseKeyStore.load(it, releaseStorePassword.toCharArray())
        }
        check(releaseKeyStore.isKeyEntry(releaseKeyAlias)) {
            "The filed Xuyinfang private-key alias is missing."
        }
        val releaseCertificate = releaseKeyStore.getCertificate(releaseKeyAlias).encoded
        val releaseCertificateSha256 = MessageDigest.getInstance("SHA-256")
            .digest(releaseCertificate).joinToString("") { "%02x".format(it) }
        check(releaseCertificateSha256 ==
            "a91fe88accabec6d404da6f93e8f1494f52b12c617c142d91d6cee6f25dc82ff") {
            "Release certificate does not match the filed Xuyinfang certificate."
        }
        if (!offlinePushEnabled) {
            logger.lifecycle("Offline push disabled: TIMPush and vendor SDKs are excluded from this build.")
            return@doLast
        }
        val requiredFiles = listOf(pushConfigFile, file("agconnect-services.json")) +
            if (dedicatedHonorPushEnabled || otherVendorPushEnabled) listOf(file("mcs-services.json")) else emptyList()
        val missingFiles = requiredFiles.filterNot { it.isFile }.map { it.relativeTo(projectDir).path }
        check(missingFiles.isEmpty()) {
            "Missing release vendor configuration: ${missingFiles.joinToString()}"
        }
        check(packagePushConfiguration != null) {
            "Push configuration must contain the current package $releaseApplicationId; do not reuse another app's credentials."
        }
        val huaweiConfig = JsonSlurper().parse(file("agconnect-services.json")) as Map<*, *>
        val huaweiClient = huaweiConfig["client"] as? Map<*, *>
        val huaweiApps = huaweiConfig["appInfos"] as? List<*>
        check(huaweiClient?.get("package_name") == releaseApplicationId ||
            huaweiApps?.any { (it as? Map<*, *>)?.get("package_name") == releaseApplicationId } == true) {
            "Huawei configuration does not contain the current package $releaseApplicationId."
        }
        val vendors = when {
            otherVendorPushEnabled -> listOf("huawei", "honor", "xiaomi", "oppo", "vivo")
            dedicatedXiaomiPushEnabled -> listOf("huawei", "xiaomi")
            dedicatedOPPOPushEnabled -> listOf("huawei", "oppo")
            dedicatedVivoPushEnabled -> listOf("huawei", "vivo")
            dedicatedHonorPushEnabled -> listOf("huawei", "honor")
            else -> listOf("huawei")
        }
        for (vendor in vendors) {
            check(packagePushConfiguration["${vendor}PushBussinessId"]?.toString()?.toLongOrNull()?.let { it > 0 } == true) {
                "Missing Tencent push certificate for $vendor and $releaseApplicationId."
            }
        }
        if (dedicatedVivoPushEnabled || otherVendorPushEnabled) {
            check(vivoAppId.isNotBlank() && vivoAppKey.isNotBlank() &&
                vivoAppId != "0" && vivoAppKey != "0") {
                "Release vivo push requires VIVO_APPID and VIVO_APPKEY."
            }
            check(vivoAppId == pushPlaceholders?.get("VIVO_APPID")?.toString() &&
                vivoAppKey == pushPlaceholders?.get("VIVO_APPKEY")?.toString()) {
                "Vivo manifest parameters must match the current package's Tencent push configuration."
            }
        }
        if (dedicatedHonorPushEnabled || otherVendorPushEnabled) {
            val honorConfig = JsonSlurper().parse(file("mcs-services.json")) as Map<*, *>
            check(honorConfig["package_name"] == releaseApplicationId) {
                "Honor configuration does not match the current package $releaseApplicationId."
            }
            check(honorAppId.isNotBlank() && honorAppId != "0") {
                "Release Honor push requires HONOR_APPID."
            }
            check(honorAppId == honorConfig["app_id"]?.toString()) {
                "Honor manifest AppID must match the downloaded Honor application configuration."
            }
        }
        if (!otherVendorPushEnabled) {
            val huaweiAppId = huaweiClient?.get("app_id")?.toString()
            check(huaweiClient?.get("package_name") == releaseApplicationId && huaweiAppId == "119729931") {
                "Huawei release requires the Xuyinfang Huawei AppGallery Connect application."
            }
            check(pushConfiguration?.keys?.all { it == "version" || it == releaseApplicationId } == true) {
                "Huawei release must not bundle push configuration for another application."
            }
            return@doLast
        }
    }
}

tasks.matching { it.name == "preReleaseBuild" }.configureEach {
    dependsOn(verifyReleaseConfiguration)
}
if (offlinePushEnabled) {
    tasks.matching { it.name.startsWith("process") && it.name.contains("Manifest") }.configureEach {
        dependsOn(generateOfflinePushManifest)
    }
}

dependencies {
    implementation(project(":uikit"))
    implementation(project(":atomic_x"))
    implementation(project(":tuicallkit-kt"))
    implementation("com.tencent.imsdk:imsdk-plus:9.0.7652")
    implementation("com.tencent.imsdk:timquic-plugin:9.0.7652")
    implementation("com.tencent.liteav.tuikit:tuicore:9.0.7652") {
        exclude("com.tencent.imsdk", "imsdk-plus")
    }
    if (offlinePushEnabled) {
        implementation("com.tencent.timpush:timpush:9.0.7652")
        implementation("com.tencent.timpush:huawei:9.0.7652")
        // HMS security-encrypt references lightweight BC APIs. No global provider registration.
        implementation("org.bouncycastle:bcprov-jdk15to18:1.87")
    }
    if (dedicatedHonorPushEnabled || otherVendorPushEnabled) {
        implementation("com.tencent.timpush:honor:9.0.7652")
    }
    if (dedicatedXiaomiPushEnabled || otherVendorPushEnabled) {
        implementation("com.tencent.timpush:xiaomi:9.0.7652")
    }
    if (dedicatedOPPOPushEnabled || otherVendorPushEnabled) {
        implementation("com.tencent.timpush:oppo:9.0.7652")
    }
    if (dedicatedVivoPushEnabled || otherVendorPushEnabled) {
        implementation("com.tencent.timpush:vivo:9.0.7652")
    }
    implementation("com.tencent:mmkv:2.4.0")
    implementation("androidx.core:core-ktx:1.10.1")
    implementation("androidx.core:core-splashscreen:1.0.1")
    implementation("androidx.appcompat:appcompat:1.7.1")
    implementation("androidx.drawerlayout:drawerlayout:1.1.1")
    implementation("androidx.browser:browser:1.8.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.activity:activity:1.8.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.6.2")
    implementation("androidx.viewpager2:viewpager2:1.1.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.swiperefreshlayout:swiperefreshlayout:1.1.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")
    implementation("com.squareup.okhttp3:okhttp:4.10.0")
    implementation("com.google.code.gson:gson:2.9.1")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
    testImplementation("junit:junit:4.13.2")
}
