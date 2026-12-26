import java.security.KeyStore
import java.net.URI
import groovy.json.JsonOutput
import javax.imageio.ImageIO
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

val brandsRoot = rootProject.file("../../brands")
fun readBrand(id: String) = (JsonSlurper().parse(brandsRoot.resolve("$id/brand.json")) as Map<*, *>)
    .mapKeys { it.key as String }
val originalBrand = readBrand("xuyinfang")
val brands = listOf("xuyinfang", "baiyu", "xuyinfangim").associateWith { id ->
    val config = when (id) {
        "xuyinfang" -> originalBrand
        "xuyinfangim" -> {
            val identity = readBrand(id)
            require(identity.keys == setOf("id", "baseBrand", "nameZh", "nameEn", "applicationId"))
            require(identity["baseBrand"] == "xuyinfang" && identity["applicationId"] == "com.sparuscorp.xuyinfangim")
            originalBrand + identity
        }
        else -> readBrand(id)
    }
    require(config["id"] == id && (config["nameZh"] as String).isNotBlank())
    require(config["logoAsset"] == "logo.png")
    require(Regex("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+").matches(config["applicationId"] as String))
    config
}
require(brands.values.map { it["applicationId"] }.distinct().size == brands.size)
val selectedBrand = providers.gradleProperty("brand").orNull
require(selectedBrand == null || selectedBrand in brands) { "Unknown brand: $selectedBrand" }

// Offline push test/release builds opt in with -PXINGDUN_OFFLINE_PUSH_ENABLED=true.
val offlinePushEnabled = (findProperty("XINGDUN_OFFLINE_PUSH_ENABLED") as String?
    ?: System.getenv("XINGDUN_OFFLINE_PUSH_ENABLED") ?: "false").let {
    require(it == "true" || it == "false") { "XINGDUN_OFFLINE_PUSH_ENABLED must be true or false." }
    it.toBoolean()
}

val clientReleaseChannel = (findProperty("XINGDUN_RELEASE_CHANNEL") as String? ?: System.getenv("XINGDUN_RELEASE_CHANNEL")) ?: "universal"
// Match the script policy even for direct Gradle, aggregate tasks and Android Studio builds.
val storeChannels = setOf("huawei", "honor", "xiaomi", "oppo", "vivo")
fun acceptsChannel(id: String) = when (id) {
    "xuyinfang" -> clientReleaseChannel in storeChannels
    "xuyinfangim" -> clientReleaseChannel == "universal"
    else -> true
}
// Gradle may abbreviate assembleXuyinfangDebug to assembleXuyinfangimDebug
// when the original variant is disabled. Never silently build a different app.
val requestedBrands = gradle.startParameter.taskNames.mapNotNull { task ->
    val name = task.substringAfterLast(':')
    when {
        name.contains("xuyinfangim", ignoreCase = true) -> "xuyinfangim"
        name.contains("xuyinfang", ignoreCase = true) -> "xuyinfang"
        else -> null
    }
}
require((selectedBrand == null || acceptsChannel(selectedBrand)) && requestedBrands.all(::acceptsChannel)) {
    "叙音坊 com.xuyinfang.app 仅限厂商渠道 $storeChannels。通用版请使用 -Pbrand=xuyinfangim -PXINGDUN_RELEASE_CHANNEL=universal。"
}
// Each store channel includes its vendor bridge and the existing Huawei fallback.
val dedicatedXiaomiPushEnabled = offlinePushEnabled && clientReleaseChannel == "xiaomi"
val dedicatedOPPOPushEnabled = offlinePushEnabled && clientReleaseChannel == "oppo"
val dedicatedVivoPushEnabled = offlinePushEnabled && clientReleaseChannel == "vivo"
val dedicatedHonorPushEnabled = offlinePushEnabled && clientReleaseChannel == "honor"
val otherVendorPushEnabled = offlinePushEnabled && clientReleaseChannel !in storeChannels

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

require(originalBrand["applicationId"] == "com.xuyinfang.app")
val releaseApplicationId = brands.getValue(selectedBrand ?: "xuyinfang")["applicationId"] as String
val supportsPush = selectedBrand == "xuyinfang" || selectedBrand == "xuyinfangim"
require(!offlinePushEnabled || supportsPush) { "Vendor push requires an explicit brand with its own configuration" }
// Keep the original plugin inputs in place. The IM package must use flavor-specific files.
val imPackage = selectedBrand == "xuyinfangim"
val vendorDirectory = if (imPackage) file("src/xuyinfangim") else projectDir
val huaweiFile = vendorDirectory.resolve("agconnect-services.json")
val honorFile = vendorDirectory.resolve("mcs-services.json")
val pushConfigFile = if (imPackage) vendorDirectory.resolve("timpush-configs.json") else file("src/main/assets/timpush-configs.json")
val pushConfiguration = if (offlinePushEnabled && pushConfigFile.isFile) {
    JsonSlurper().parse(pushConfigFile) as? Map<*, *>
} else null
val packagePushConfiguration = pushConfiguration?.get(releaseApplicationId) as? Map<*, *>
val pushPlaceholders = packagePushConfiguration?.get("manifestPlaceholders") as? Map<*, *>

if (offlinePushEnabled && imPackage) {
    require(packagePushConfiguration != null && pushConfiguration != null && pushConfiguration.keys.all { it == "version" || it == releaseApplicationId }) {
        "Missing or mixed TIMPush configuration for $releaseApplicationId"
    }
    require(huaweiFile.isFile && (!(dedicatedHonorPushEnabled || otherVendorPushEnabled) || honorFile.isFile)) {
        "Missing vendor configuration for $releaseApplicationId"
    }
}
if (offlinePushEnabled && huaweiFile.isFile) {
    apply(plugin = "com.huawei.agconnect")
}
if ((dedicatedHonorPushEnabled || otherVendorPushEnabled) && honorFile.isFile) {
    apply(plugin = "com.hihonor.mcs.asplugin")
}

fun option(key: String) = providers.gradleProperty(key).orElse(providers.environmentVariable(key)).orNull
val versionOverride = option("VERSION_NAME")
val codeOverride = option("VERSION_CODE")
require((versionOverride == null) == (codeOverride == null)) { "Provide both version fields" }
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
val offlinePushManifest = layout.buildDirectory.file("generated/offlinePush/$selectedBrand/$clientReleaseChannel/AndroidManifest.xml")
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

require(!debugUseReleaseSigning || supportsPush)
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

    flavorDimensions += "brand"
    // Only generated assets can enter the APK. The local TIMPush file lives in main/assets.
    sourceSets.getByName("main").assets.setSrcDirs(emptyList<String>())
    for ((id, config) in brands) {
        val baseBrand = config["baseBrand"] as? String ?: id
        val directory = brandsRoot.resolve(baseBrand)
        val settings = config["android"] as Map<*, *>
        val legal = config["legal"] as Map<*, *>
        val localDocuments = (legal["agreementUrlZh"] as String).isBlank() &&
            (legal["privacyUrlZh"] as String).isBlank()
        val documentDirectory = if (localDocuments) file("src/brandLegalTemplates") else directory.resolve("legal")
        val documentFiles = listOf("xingdun-user-agreement-android.html", "xingdun-privacy-policy-android.html")
        val localOrigin = "https://appassets.androidplatform.net/legal/"
        val appCode = config["updateApp"] as String
        val api = settings["apiBaseUrl"] as String
        val host = URI(api).host.orEmpty()
        val invite = URI(settings["inviteUrl"] as String)
        val channelVersions = settings["channelVersions"] as Map<*, *>
        val version = channelVersions[clientReleaseChannel]?.let { it as Map<*, *> } ?: settings
        require(Regex("^[a-z][a-z0-9_-]{0,31}$").matches(appCode) && URI(api).scheme == "https" && host.isNotBlank())
        require(listOf("agreementVersion", "privacyVersion").all { !(legal[it] as? String).isNullOrBlank() })
        if (!localDocuments) {
            require(listOf("agreementUrlZh", "privacyUrlZh").all {
                val uri = URI(legal[it] as String)
                uri.scheme == "https" && !uri.host.isNullOrBlank()
            })
            require(legal["agreementUrlZh"] != legal["privacyUrlZh"])
        }
        if (baseBrand == "xuyinfang" || invite.toString().isNotEmpty()) {
            require(invite.scheme == "https" && !invite.host.isNullOrBlank() && !invite.path.isNullOrBlank())
        }
        if (baseBrand == "xuyinfang") require(!localDocuments && appCode == "xuyinfang")
        if (id == "baiyu") require(appCode == "baiyu" && config["applicationId"] == "com.baiyu365.app")
        if (selectedBrand == id || (selectedBrand == null && id == "xuyinfang")) {
            require(option("XINGDUN_APP_CODE")?.let { it == appCode } != false)
            require(option("XINGDUN_API_BASE_URL")?.let { it == api } != false)
        }
        productFlavors.create(id) {
            dimension = "brand"
            applicationId = config["applicationId"] as String
            val override = (selectedBrand ?: "xuyinfang") == id && versionOverride != null
            versionCode = if (override) codeOverride!!.toInt() else (version["versionCode"] as? Int ?: error("Missing versionCode for $id"))
            versionName = if (override) versionOverride else version["versionName"] as String
            require(versionCode!! > 0 && Regex("[0-9]+[.][0-9]+[.][0-9]+([-+][A-Za-z0-9.-]+)?").matches(versionName!!))
            fun field(name: String, value: String) = buildConfigField("String", name, JsonOutput.toJson(value))
            field("XINGDUN_API_BASE_URL", api)
            field("XINGDUN_APP_CODE", appCode)
            field("CENTRAL_HOST", host)
            field("BACKUP_HOSTS", (settings["backupOrigins"] as List<*>).joinToString(",") { URI(it as String).host })
            field("INVITE_HOST", invite.host.orEmpty())
            field("INVITE_PATH", invite.path.orEmpty())
            field("INVITE_SCHEME", settings["inviteScheme"] as String)
            field("AGREEMENT_URL", if (localDocuments) localOrigin + documentFiles[0] else legal["agreementUrlZh"] as String)
            field("PRIVACY_URL", if (localDocuments) localOrigin + documentFiles[1] else legal["privacyUrlZh"] as String)
            field("ABOUT_URL", legal["aboutUrl"] as String)
            field("AGREEMENT_VERSION", legal["agreementVersion"] as String)
            field("PRIVACY_VERSION", legal["privacyVersion"] as String)
            // Keep the server's Android contract revisions separate from the local text identity.
            val revision = if (localDocuments) {
                val digest = MessageDigest.getInstance("SHA-256")
                digest.update(JsonOutput.toJson(listOf(config["nameZh"], config["applicationId"], legal)).toByteArray())
                documentFiles.forEach { digest.update(documentDirectory.resolve(it).readBytes()) }
                digest.digest().take(8).joinToString("") { "%02x".format(it) }
            } else ""
            field("LOCAL_DOCUMENT_REVISION", revision)
            manifestPlaceholders["inviteHost"] = invite.host.orEmpty()
            manifestPlaceholders["invitePath"] = invite.path.orEmpty()
            manifestPlaceholders["inviteScheme"] = settings["inviteScheme"] as String
            manifestPlaceholders["distributionKey"] = (config["applicationId"] as String).removeSuffix(".app") + ".distribution.channel"
        }

        val output = layout.buildDirectory.dir("generated/brands/$id/$clientReleaseChannel/$offlinePushEnabled")
        val logo = directory.resolve("logo.png")
        val zh = config["nameZh"] as String
        val en = (config["nameEn"] as String).ifBlank { zh }
        val cap = id.replaceFirstChar { it.uppercase() }
        val generate = tasks.register<Sync>("generate${cap}Brand") {
            inputs.file(brandsRoot.resolve("$id/brand.json"))
            inputs.file(directory.resolve("brand.json"))
            inputs.file(logo)
            doFirst {
                require(logo.canonicalFile.parentFile == directory.canonicalFile && ImageIO.read(logo) != null)
            }
            into(output)
            from(logo) {
                into("res/drawable-nodpi")
                rename { "xingdun_brand_logo.png" }
            }
            from("src/brandTemplates") {
                into("res")
                filteringCharset = "UTF-8"
                filter { line: String ->
                    line.replace("{{nameZh}}", zh).replace("{{nameEn}}", en)
                        .replace("{{host}}", host)
                }
            }
            from("src/main/assets") {
                into("assets")
                exclude("timpush-configs.json", "legal/**")
            }
            documentFiles.forEach { inputs.file(documentDirectory.resolve(it)) }
            from(documentDirectory) {
                into("assets/legal")
                if (id != baseBrand) {
                    filteringCharset = "UTF-8"
                    filter { line: String -> line.replace(originalBrand["nameZh"] as String, zh)
                        .replace(originalBrand["applicationId"] as String, config["applicationId"] as String) }
                } else if (localDocuments) {
                    require(!offlinePushEnabled || selectedBrand != id)
                    filteringCharset = "UTF-8"
                    fun escape(value: String) = value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                    val operator = escape((legal["operatorName"] as? String).orEmpty().trim())
                    val contacts = listOf("contactEmail", "contactPhone")
                        .mapNotNull { (legal[it] as? String)?.trim()?.takeIf(String::isNotEmpty) }
                        .joinToString(" · ") { escape(it) }
                    val contactLine = if (contacts.isNotBlank()) "联系方式为 $contacts。" else "您可通过应用内「帮助与反馈」联系我们。"
                    filter { line: String -> line.replace("{{nameZh}}", escape(zh))
                        .replace("{{applicationId}}", escape(config["applicationId"] as String))
                        .replace("{{operatorLine}}", if (operator.isEmpty()) "" else "<p class=\"meta\">$operator</p>")
                        .replace("{{operatorNotice}}", if (operator.isEmpty()) "" else "${operator}是服务提供者和个人信息处理者。")
                        .replace("{{contactLine}}", contactLine)
                        .replace("{{agreementVersion}}", escape(legal["agreementVersion"] as String))
                        .replace("{{privacyVersion}}", escape(legal["privacyVersion"] as String)) }
                }
            }
            if (selectedBrand == id && offlinePushEnabled) from(pushConfigFile) { into("assets") }
        }
        sourceSets.getByName(id).apply {
            if (id != baseBrand) manifest.srcFile("src/$baseBrand/AndroidManifest.xml")
            res.srcDir(output.map { it.dir("res") })
            assets.srcDir(output.map { it.dir("assets") })
        }
        if (id != baseBrand) {
            sourceSets.getByName("test$cap").java.srcDir("src/test${baseBrand.replaceFirstChar { it.uppercase() }}/java")
        }
        // Xuyinfang is a prefix of Xuyinfangim. Match only this flavor's build types.
        tasks.matching { it.name == "pre${cap}DebugBuild" || it.name == "pre${cap}ReleaseBuild" }
            .configureEach { dependsOn(generate) }
    }

    defaultConfig {
        minSdk = 23
        targetSdk = 36
        buildConfigField("boolean", "XINGDUN_HOME_ENABLED", homeEnabled.toString())
        buildConfigField("String", "XINGDUN_ENVIRONMENT", "\"prod\"")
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
            if (releaseSigningReady && selectedBrand != null) {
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
        val expectedCertificate = when (selectedBrand) {
            "xuyinfang", "xuyinfangim" -> "a91fe88accabec6d404da6f93e8f1494f52b12c617c142d91d6cee6f25dc82ff"
            "baiyu" -> {
                check(clientReleaseChannel == "universal" && !offlinePushEnabled) {
                    "Baiyu release requires the universal channel without vendor push."
                }
                val settings = brands.getValue("baiyu")["android"] as Map<*, *>
                settings["releaseCertificateSha256"] as String
            }
            else -> error("Release requires an explicit -Pbrand.")
        }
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
            "The selected brand's private-key alias is missing."
        }
        val releaseCertificate = releaseKeyStore.getCertificate(releaseKeyAlias).encoded
        val releaseCertificateSha256 = MessageDigest.getInstance("SHA-256")
            .digest(releaseCertificate).joinToString("") { "%02x".format(it) }
        check(releaseCertificateSha256 == expectedCertificate) {
            "Release certificate does not match the selected brand."
        }
        if (!offlinePushEnabled) {
            logger.lifecycle("Offline push disabled: TIMPush and vendor SDKs are excluded from this build.")
            return@doLast
        }
        val requiredFiles = listOf(pushConfigFile, huaweiFile) +
            if (dedicatedHonorPushEnabled || otherVendorPushEnabled) listOf(honorFile) else emptyList()
        val missingFiles = requiredFiles.filterNot { it.isFile }.map { it.relativeTo(projectDir).path }
        check(missingFiles.isEmpty()) {
            "Missing release vendor configuration: ${missingFiles.joinToString()}"
        }
        check(packagePushConfiguration != null) {
            "Push configuration must contain the current package $releaseApplicationId; do not reuse another app's credentials."
        }
        val huaweiConfig = JsonSlurper().parse(huaweiFile) as Map<*, *>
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
            val honorConfig = JsonSlurper().parse(honorFile) as Map<*, *>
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
        if (!otherVendorPushEnabled || imPackage) {
            val huaweiAppId = huaweiClient?.get("app_id")?.toString()
            check(huaweiClient?.get("package_name") == releaseApplicationId &&
                (if (imPackage) huaweiAppId?.toLongOrNull()?.let { it > 0 && it != 119729931L } == true
                else huaweiAppId == "119729931")) {
                "Huawei release requires the AppGallery Connect application for $releaseApplicationId."
            }
            check(pushConfiguration?.keys?.all { it == "version" || it == releaseApplicationId } == true) {
                "Huawei release must not bundle push configuration for another application."
            }
            return@doLast
        }
    }
}

androidComponents.beforeVariants { variant ->
    val brand = variant.productFlavors.single { it.first == "brand" }.second
    if ((selectedBrand != null && brand != selectedBrand) || !acceptsChannel(brand)) variant.enable = false
}
val releasePreBuilds = brands.keys.map { "pre${it.replaceFirstChar { c -> c.uppercase() }}ReleaseBuild" }
tasks.matching { it.name in releasePreBuilds }.configureEach {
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
