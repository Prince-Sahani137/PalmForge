package dev.aienv

import org.json.JSONObject
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

/**
 * Explanation for a blocked editor file operation. Names a missing/disabled Termux explicitly instead
 * of falling back to the generic capability-diagnostics text.
 */
fun editorBlockedReason(
    plan: ExecutionPlan, termuxInstalled: Boolean, termuxPermission: Boolean, consequence: String,
): String {
    val tail = if (consequence.endsWith(".")) consequence else "$consequence."
    return when {
        !termuxInstalled -> "Termux is not installed, so $tail"
        !termuxPermission -> "Termux command permission is not granted, so $tail"
        plan.missingTools.contains("diagnostics") ->
            "Termux is unavailable (disabled or not responding), so $tail"
        plan.blockedReason.isNotBlank() -> plan.blockedReason
        else -> "The Termux workspace is unavailable, so $tail"
    }
}

/** The three execution environments PalmForge knows about. Nothing else is selected implicitly. */
enum class ExecutionTarget {
    ANDROID_NATIVE,
    TERMUX,
    DEBIAN_PROOT,
}

/** What kind of work is being requested. Native categories never need a CLI toolchain. */
enum class TaskCategory {
    FILE_BROWSE,
    FILE_READ,
    FILE_WRITE,
    METADATA,
    SNAPSHOT,
    APP_OPERATION,
    GIT,
    BUILD,
    TEST,
    RUN,
    DIAGNOSTIC,
    TOOLCHAIN,
    OPENCODE,
    ENVIRONMENT_SETUP,
    OTHER,
}

/** Estimated resources for a task. Every field is optional; zero means the check is not applicable. */
data class ResourceEstimate(
    val ramMb: Long = 0,
    val storageMb: Long = 0,
    val heavy: Boolean = false,
)

/**
 * One request for the execution router. [requestedTarget] is only an untrusted hint from the UI or
 * an AI and is validated locally; capabilities always come from a real diagnostic snapshot.
 */
data class ExecutionRequest(
    val projectId: String,
    val projectDirectory: String,
    val category: TaskCategory,
    val operation: String,
    val command: String = "",
    val requiredTools: Set<String> = emptySet(),
    val resourceEstimate: ResourceEstimate? = null,
    val needsConfirmation: Boolean = false,
    val requestedTarget: ExecutionTarget? = null,
    val debianNeeded: Boolean = false,
    val debianReason: String = "",
    val requiresAndroidSdk: Boolean = false,
    val requiresWorkspace: Boolean = true,
    val allowDebianFallback: Boolean = true,
)

data class ExecutionPlan(
    val target: ExecutionTarget,
    val reason: String,
    val requiredTools: List<String>,
    val missingTools: List<String>,
    val resourceWarnings: List<String>,
    val needsApproval: Boolean,
    val setupRequired: Boolean = false,
    val setupItems: List<String> = emptyList(),
    val ready: Boolean = true,
    val blockedReason: String = "",
    val resourceEstimate: ResourceEstimate = ResourceEstimate(),
    val notes: List<String> = emptyList(),
) {
    /** Human-readable lines shown in the result panel and job history. */
    fun summaryLines(): List<String> = buildList {
        add("Environment: ${target.name}" + if (ready) "" else " (not ready)")
        if (reason.isNotBlank()) add("Why: $reason")
        if (requiredTools.isNotEmpty()) add("Required tools: ${requiredTools.joinToString(", ")}")
        if (missingTools.isNotEmpty()) add("Missing: ${missingTools.joinToString(", ")}")
        resourceWarnings.forEach { add("Resource warning: $it") }
        notes.forEach { add("Note: $it") }
        if (setupRequired) add("Environment setup needs a separate approval; nothing is installed automatically.")
    }
}

fun parseRequestedTarget(hint: String?): ExecutionTarget? = when (hint?.trim()?.lowercase()) {
    "android", "android-native", "android_native", "native" -> ExecutionTarget.ANDROID_NATIVE
    "termux" -> ExecutionTarget.TERMUX
    "debian", "debian-proot", "debian_proot", "proot" -> ExecutionTarget.DEBIAN_PROOT
    else -> null
}

fun validateProjectSlug(slug: String, allowDefault: Boolean = false): Boolean =
    slug.length in 1..64 && Regex("^[a-z0-9][a-z0-9-]*$").matches(slug) && (slug != "default" || allowDefault)

/** Project folders are always exactly one safe folder name under ~/projects. */
fun validateProjectDirectory(directory: String): String? {
    if (directory.length > 90 || directory.any { it.code < 0x20 || it.code == 0x7f } || directory.contains('\\')) {
        return "Invalid project directory."
    }
    if (!directory.startsWith("~/projects/")) return "Project directory must be under ~/projects/."
    val slug = directory.removePrefix("~/projects/")
    if (slug.contains('/') || slug.contains("..") || !validateProjectSlug(slug, allowDefault = true)) {
        return "Invalid project folder name."
    }
    return null
}

private val SAFE_NAME = Regex("^[A-Za-z0-9][A-Za-z0-9._:@-]{0,63}$")

// ---- Capability diagnostics (pure parsing) ----

data class ToolInfo(val installed: Boolean, val version: String = "")

/** Parsed output of project.sh's read-only `diagnostics` operation. */
data class ExecutionDiagnostics(
    val workspaceAvailable: Boolean,
    val files: Set<String>,
    val packageJson: String = "",
    val gradleBuild: String = "",
    val gradleSettings: String = "",
    val makefile: String = "",
    val gradlewExecutable: Boolean = true,
    val tools: Map<String, ToolInfo> = emptyMap(),
    val prootDistroInstalled: Boolean = false,
    val debianInstalled: Boolean = false,
    val debianTools: Map<String, ToolInfo> = emptyMap(),
    val androidSdkAvailable: Boolean = false,
    val availableRamMb: Long? = null,
    val availableStorageMb: Long? = null,
) {
    fun inspection(): ProjectInspection = ProjectInspection(
        files = files,
        packageJson = packageJson,
        gradleBuild = gradleBuild,
        gradleSettings = gradleSettings,
        makefile = makefile,
        gradlewExecutable = gradlewExecutable,
    )
}

private val KNOWN_PROJECT_FILES = setOf(
    "package.json", "package-lock.json", "pnpm-lock.yaml", "yarn.lock", "bun.lock", "bun.lockb",
    "pyproject.toml", "requirements.txt", "setup.py",
    "settings.gradle", "settings.gradle.kts", "build.gradle", "build.gradle.kts", "gradlew",
    "Cargo.toml", "go.mod", "pom.xml", "Makefile", "index.html", "local.properties", "main.py",
    "tests", "test_python",
)

private fun decodeBase64Text(value: String, maxBytes: Int = 80_000): String? {
    if (value.isBlank() || value.length > maxBytes * 2) return null
    return runCatching {
        val bytes = Base64.getDecoder().decode(value)
        if (bytes.size > maxBytes) null else String(bytes, Charsets.UTF_8)
    }.getOrNull()
}

private fun cleanVersion(value: String): String =
    value.map { if (it == '\n' || it == '\r' || it == '\t' || it.code < 0x20 || it.code == 0x7f) ' ' else it }
        .joinToString("").trim().take(80)

/**
 * Strictly parses the structured diagnostics block. A truncated or malformed block returns null so
 * the router never replaces real facts with half-read guesses.
 */
fun parseExecutionDiagnostics(text: String): ExecutionDiagnostics? {
    var started = false
    var ended = false
    var workspace = false
    var proot = false
    var debian = false
    var debianOpencode = false
    var sdk = false
    var gradlewExec = true
    val files = sortedSetOf<String>()
    val tools = sortedMapOf<String, ToolInfo>()
    val debianTools = sortedMapOf<String, ToolInfo>()
    var packageJson = ""
    var gradleBuild = ""
    var gradleSettings = ""
    var makefile = ""
    var memKb: Long? = null
    var storageKb: Long? = null
    for (raw in text.lineSequence()) {
        val line = raw.trimEnd('\r')
        if (line == "PF_DIAG\t1") { started = true; continue }
        if (!started) continue
        if (line == "PF_DIAG_END") { ended = true; break }
        val p = line.split('\t')
        fun onOff(v: String) = v == "1"
        when (p.getOrNull(0)) {
            "PF_TERMUX" -> { /* script reachability is combined with Android facts by the caller */ }
            "PF_WORKSPACE" -> workspace = onOff(p.getOrNull(1).orEmpty())
            "PF_PROOT_DISTRO" -> proot = onOff(p.getOrNull(1).orEmpty())
            "PF_DEBIAN" -> debian = onOff(p.getOrNull(1).orEmpty())
            "PF_DEBIAN_OPENCODE" -> debianOpencode = onOff(p.getOrNull(1).orEmpty())
            "PF_ANDROID_SDK" -> sdk = onOff(p.getOrNull(1).orEmpty())
            "PF_GRADLEW_EXEC" -> gradlewExec = onOff(p.getOrNull(1).orEmpty())
            "PF_MEM_AVAILABLE_KB" -> p.getOrNull(1)?.toLongOrNull()?.takeIf { it >= 0 }?.let { memKb = it }
            "PF_STORAGE_AVAILABLE_KB" -> p.getOrNull(1)?.toLongOrNull()?.takeIf { it >= 0 }?.let { storageKb = it }
            "PF_FILE" -> p.getOrNull(1)?.takeIf { it in KNOWN_PROJECT_FILES }?.let { files += it }
            "PF_TOOL" -> {
                val name = p.getOrNull(1).orEmpty()
                if (SAFE_NAME.matches(name)) {
                    val installed = p.getOrNull(2) == "1"
                    val version = decodeBase64Text(p.getOrNull(3).orEmpty(), 512)?.let(::cleanVersion).orEmpty()
                    tools[name] = ToolInfo(installed, version)
                }
            }
            "PF_DEBIAN_TOOL" -> {
                val name = p.getOrNull(1).orEmpty()
                if (SAFE_NAME.matches(name)) debianTools[name] = ToolInfo(p.getOrNull(2) == "1")
            }
            "PF_PACKAGE_JSON_B64" -> packageJson = decodeBase64Text(p.getOrNull(1).orEmpty()) ?: packageJson
            "PF_GRADLE_BUILD_B64" -> gradleBuild = decodeBase64Text(p.getOrNull(1).orEmpty()) ?: gradleBuild
            "PF_GRADLE_SETTINGS_B64" -> gradleSettings = decodeBase64Text(p.getOrNull(1).orEmpty()) ?: gradleSettings
            "PF_MAKEFILE_B64" -> makefile = decodeBase64Text(p.getOrNull(1).orEmpty()) ?: makefile
        }
    }
    if (!started || !ended) return null
    if (debianOpencode) debianTools["opencode"] = ToolInfo(true)
    return ExecutionDiagnostics(
        workspaceAvailable = workspace,
        files = files,
        packageJson = packageJson,
        gradleBuild = gradleBuild,
        gradleSettings = gradleSettings,
        makefile = makefile,
        gradlewExecutable = gradlewExec,
        tools = tools,
        prootDistroInstalled = proot,
        debianInstalled = debian,
        debianTools = debianTools,
        androidSdkAvailable = sdk,
        availableRamMb = memKb?.let { it / 1024 },
        availableStorageMb = storageKb?.let { it / 1024 },
    )
}

/** A capability snapshot built only from measured facts: Android probes plus real Termux diagnostics. */
data class CapabilitySnapshot(
    val termuxInstalled: Boolean = false,
    val termuxPermission: Boolean = false,
    val workspaceAvailable: Boolean = false,
    val tools: Map<String, ToolInfo> = emptyMap(),
    val prootDistroInstalled: Boolean = false,
    val debianInstalled: Boolean = false,
    val debianTools: Map<String, ToolInfo> = emptyMap(),
    val androidSdkAvailable: Boolean = false,
    val availableRamMb: Long? = null,
    val availableStorageMb: Long? = null,
    val runningJobs: Int = 0,
    val capturedAt: Long = 0,
    val diagnosticsValid: Boolean = true,
    val inspection: ProjectInspection = ProjectInspection(emptySet()),
) {
    fun hasTool(name: String): Boolean = tools[name]?.installed == true
    fun hasDebianTool(name: String): Boolean = debianTools[name]?.installed == true
    val debianAvailable: Boolean get() = prootDistroInstalled && debianInstalled
}

fun ExecutionDiagnostics.toCapabilitySnapshot(
    termuxInstalled: Boolean,
    termuxPermission: Boolean,
    runningJobs: Int = 0,
    capturedAt: Long = 0,
    fallbackRamMb: Long? = null,
    fallbackStorageMb: Long? = null,
): CapabilitySnapshot = CapabilitySnapshot(
    termuxInstalled = termuxInstalled,
    termuxPermission = termuxPermission,
    workspaceAvailable = workspaceAvailable,
    tools = tools,
    prootDistroInstalled = prootDistroInstalled,
    debianInstalled = debianInstalled,
    debianTools = debianTools,
    androidSdkAvailable = androidSdkAvailable,
    availableRamMb = availableRamMb ?: fallbackRamMb,
    availableStorageMb = availableStorageMb ?: fallbackStorageMb,
    runningJobs = runningJobs,
    capturedAt = capturedAt,
    inspection = inspection(),
)

/** Small time-bounded cache. Invalidate explicitly after an operation that can change the environment. */
class CapabilityCache<T : Any>(
    val ttlMs: Long = 60_000L,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private data class Entry<T>(val value: T, val storedAt: Long)
    private val entries = ConcurrentHashMap<String, Entry<T>>()

    fun get(key: String): T? {
        val e = entries[key] ?: return null
        if (clock() - e.storedAt > ttlMs) {
            entries.remove(key, e)
            return null
        }
        return e.value
    }

    fun put(key: String, value: T) {
        entries[key] = Entry(value, clock())
    }

    fun invalidate(key: String? = null) {
        if (key == null) entries.clear() else entries.remove(key)
    }

    fun ageMs(key: String): Long? = entries[key]?.let { clock() - it.storedAt }
}

// ---- Project ecosystem detection and build/test profiles ----

enum class Ecosystem(val label: String) {
    NODE("Node.js"),
    PYTHON("Python"),
    GRADLE_ANDROID("Gradle/Android"),
    RUST("Rust"),
    GO("Go"),
    MAVEN("Maven"),
    MAKE("Make"),
    STATIC_WEB("Static web"),
}

data class ProjectInspection(
    val files: Set<String>,
    val packageJson: String = "",
    val gradleBuild: String = "",
    val gradleSettings: String = "",
    val makefile: String = "",
    val gradlewExecutable: Boolean = true,
) {
    fun has(file: String): Boolean = file in files
}

data class ProfileCommand(
    val kind: String,
    val command: String,
    val label: String,
    val requiredTools: Set<String>,
    val requiresAndroidSdk: Boolean = false,
)

data class ProjectProfile(
    val ecosystems: List<Ecosystem>,
    val nodePackageManager: String = "",
    val scripts: Set<String> = emptySet(),
    val commands: List<ProfileCommand> = emptyList(),
    val missingCapabilities: List<String> = emptyList(),
    val notes: List<String> = emptyList(),
    val files: Set<String> = emptySet(),
    val requiresAndroidSdk: Boolean = false,
) {
    fun commandsFor(kind: String): List<ProfileCommand> = commands.filter { it.kind == kind }
    fun firstCommand(kind: String): ProfileCommand? = commands.firstOrNull { it.kind == kind }
}

fun detectEcosystems(files: Set<String>): List<Ecosystem> = buildList {
    if (listOf("package.json", "package-lock.json", "pnpm-lock.yaml", "yarn.lock", "bun.lock", "bun.lockb").any { it in files }) {
        add(Ecosystem.NODE)
    }
    if (listOf("pyproject.toml", "requirements.txt", "setup.py").any { it in files }) add(Ecosystem.PYTHON)
    if (listOf("settings.gradle", "settings.gradle.kts", "build.gradle", "build.gradle.kts", "gradlew").any { it in files }) {
        add(Ecosystem.GRADLE_ANDROID)
    }
    if ("Cargo.toml" in files) add(Ecosystem.RUST)
    if ("go.mod" in files) add(Ecosystem.GO)
    if ("pom.xml" in files) add(Ecosystem.MAVEN)
    if ("Makefile" in files) add(Ecosystem.MAKE)
    if ("index.html" in files) add(Ecosystem.STATIC_WEB)
}

private val SAFE_SCRIPT_NAME = Regex("^[A-Za-z0-9][A-Za-z0-9:_-]{0,63}$")

private fun nodeManager(inspection: ProjectInspection, parsed: JSONObject?): Pair<String, List<String>> {
    val notes = mutableListOf<String>()
    val declared = parsed?.optString("packageManager")?.substringBefore('@')?.trim()?.lowercase().orEmpty()
    val locks = listOf("pnpm-lock.yaml", "yarn.lock", "bun.lock", "bun.lockb", "package-lock.json").filter { inspection.has(it) }
    val manager = when {
        inspection.has("pnpm-lock.yaml") -> "pnpm"
        inspection.has("yarn.lock") -> "yarn"
        inspection.has("bun.lock") || inspection.has("bun.lockb") -> "bun"
        inspection.has("package-lock.json") -> "npm"
        declared in setOf("npm", "pnpm", "yarn", "bun") -> declared
        else -> "npm"
    }
    if (locks.size > 1) notes += "Multiple Node lockfiles found (${locks.joinToString(", ")}); using $manager from the lockfile."
    return manager to notes
}

private fun nodeScriptCommand(manager: String, script: String): String = when (manager) {
    "npm" -> when (script) {
        "test" -> "npm test"
        "start" -> "npm start"
        else -> "npm run $script"
    }
    "pnpm" -> "pnpm run $script"
    "yarn" -> "yarn run $script"
    "bun" -> "bun run $script"
    else -> "npm run $script"
}

private fun looksLikeAndroidGradle(text: String, inspection: ProjectInspection): Boolean {
    if (inspection.has("local.properties")) return true
    if (text.isBlank()) return false
    return Regex("com\\.android\\.(application|library)|apply\\s+plugin\\s*:\\s*[\"']com\\.android|id\\s*\\(?\\s*[\"']com\\.android|android\\s*\\{")
        .containsMatchIn(text)
}

/**
 * Builds commands only from files that really exist, declared scripts, the selected lockfile manager
 * and tools that are really installed. Missing tools are reported, never silently installed.
 */
fun buildProjectProfile(inspection: ProjectInspection, capabilities: CapabilitySnapshot): ProjectProfile {
    val ecosystems = detectEcosystems(inspection.files)
    val notes = mutableListOf<String>()
    val missing = linkedSetOf<String>()
    val commands = mutableListOf<ProfileCommand>()
    var requiresAndroidSdk = false

    val envProblems = buildList {
        if (!capabilities.termuxInstalled) add("termux")
        else if (!capabilities.termuxPermission) add("termux.permission")
        if (!capabilities.workspaceAvailable) add("workspace")
    }
    if (ecosystems.any { it != Ecosystem.STATIC_WEB }) missing += envProblems

    fun addCommand(kind: String, command: String, label: String, tools: Set<String>, sdk: Boolean = false) {
        val problems = mutableListOf<String>()
        problems += envProblems
        tools.filter { !capabilities.hasTool(it) }.forEach { problems += it }
        if (sdk && !capabilities.androidSdkAvailable) problems += "Android SDK"
        if (problems.isEmpty()) {
            commands += ProfileCommand(kind, command, label, tools, sdk)
        } else {
            missing += problems
        }
    }

    var nodeManagerName = ""
    var scripts: Set<String> = emptySet()

    for (eco in ecosystems) {
        when (eco) {
            Ecosystem.NODE -> {
                val parsed = runCatching { JSONObject(inspection.packageJson) }.getOrNull()
                if (parsed == null && inspection.packageJson.isNotBlank()) {
                    notes += "package.json could not be parsed; Node scripts are not offered."
                } else if (parsed == null && inspection.has("package.json")) {
                    notes += "package.json could not be read; Node scripts are not offered."
                }
                val (manager, managerNotes) = nodeManager(inspection, parsed)
                nodeManagerName = manager
                notes += managerNotes
                val scriptsObj = parsed?.optJSONObject("scripts")
                scripts = scriptsObj?.keys()?.asSequence()
                    ?.filter { SAFE_SCRIPT_NAME.matches(it) && scriptsObj.opt(it) is String }
                    ?.toSet().orEmpty()
                val tools = setOf("node", manager)
                if (!inspection.has("package.json")) {
                    notes += "Node lockfile detected without package.json; no Node scripts are declared."
                } else {
                    if (scripts.isEmpty() && parsed != null) notes += "package.json declares no runnable scripts."
                    val buildScript = listOf("build", "compile").firstOrNull { it in scripts }
                    if (buildScript != null) {
                        addCommand("build", nodeScriptCommand(manager, buildScript), "Node $buildScript", tools)
                    } else if (parsed != null) notes += "No build script is declared in package.json."
                    if ("test" in scripts) addCommand("test", nodeScriptCommand(manager, "test"), "Node test", tools)
                    else if (parsed != null) notes += "No test script is declared in package.json."
                    val runScript = listOf("start", "dev").firstOrNull { it in scripts }
                    if (runScript != null) addCommand("run", nodeScriptCommand(manager, runScript), "Node $runScript", tools)
                    if ("lint" in scripts) addCommand("lint", nodeScriptCommand(manager, "lint"), "Node lint", tools)
                }
                notes += "Node dependencies are not installed automatically."
            }
            Ecosystem.PYTHON -> {
                val tools = setOf("python3")
                addCommand("build", "python3 -m compileall .", "Python compile", tools)
                if (inspection.has("tests") || inspection.has("test_python")) {
                    addCommand("test", "python3 -m unittest discover -v", "Python unittest", tools)
                } else {
                    notes += "No Python tests were detected; no test command is offered."
                }
                if (inspection.has("main.py")) addCommand("run", "python3 main.py", "Python main.py", tools)
                notes += "Python packages are not installed automatically."
            }
            Ecosystem.GRADLE_ANDROID -> {
                val combined = inspection.gradleBuild + "\n" + inspection.gradleSettings
                val android = looksLikeAndroidGradle(combined, inspection)
                if (android) requiresAndroidSdk = true
                val hasWrapper = inspection.has("gradlew")
                val prefix = when {
                    hasWrapper && inspection.gradlewExecutable -> "./gradlew"
                    hasWrapper -> "sh ./gradlew"
                    else -> "gradle"
                }
                val tools = if (hasWrapper) setOf("java") else setOf("java", "gradle")
                val buildTask = if (android) "assembleDebug" else "build"
                addCommand("build", "$prefix $buildTask", if (android) "Android assembleDebug" else "Gradle build", tools, android)
                addCommand("test", "$prefix test", if (android) "Android test" else "Gradle test", tools, android)
                if (!hasWrapper) notes += "No Gradle wrapper (gradlew) was found; using an installed gradle if present."
                if (android && !capabilities.androidSdkAvailable) missing += "Android SDK"
                notes += "Gradle dependencies are not downloaded or installed automatically."
            }
            Ecosystem.RUST -> {
                val tools = setOf("cargo", "rustc")
                addCommand("build", "cargo build", "Cargo build", tools)
                addCommand("test", "cargo test", "Cargo test", tools)
                notes += "Cargo dependencies are not fetched automatically."
            }
            Ecosystem.GO -> {
                val tools = setOf("go")
                addCommand("build", "go build ./...", "Go build", tools)
                addCommand("test", "go test ./...", "Go test", tools)
                notes += "Go modules are not downloaded automatically."
            }
            Ecosystem.MAVEN -> {
                val tools = setOf("mvn", "java")
                addCommand("build", "mvn package", "Maven package", tools)
                addCommand("test", "mvn test", "Maven test", tools)
                notes += "Maven dependencies are not fetched automatically."
            }
            Ecosystem.MAKE -> {
                val tools = setOf("make")
                addCommand("build", "make", "Make", tools)
                val makefile = inspection.makefile
                val testTarget = Regex("(?m)^test\\s*:").containsMatchIn(makefile)
                val runTarget = Regex("(?m)^run\\s*:").containsMatchIn(makefile)
                if (testTarget) addCommand("test", "make test", "Make test", tools)
                else if (makefile.isNotBlank()) notes += "Makefile declares no test target."
                if (runTarget) addCommand("run", "make run", "Make run", tools)
            }
            Ecosystem.STATIC_WEB -> notes += "Static web files (index.html) detected; there is no build or test step declared."
        }
    }

    if (ecosystems.isEmpty()) notes += "No supported project configuration file was detected."
    val missingList = missing.toList().distinct()
    return ProjectProfile(
        ecosystems = ecosystems,
        nodePackageManager = nodeManagerName,
        scripts = scripts,
        commands = commands.distinctBy { it.kind to it.command },
        missingCapabilities = missingList,
        notes = notes.distinct(),
        files = inspection.files,
        requiresAndroidSdk = requiresAndroidSdk,
    )
}

private val TEST_COMMAND_HINT = Regex(
    "(?i)(^|[^a-z0-9])(test|tests|pytest|unittest|jest|vitest|ctest|lint|typecheck|check)([^a-z0-9]|$)"
)
private val BUILD_COMMAND_HINT = Regex(
    "(?i)(^|[^a-z0-9])(build|compile|compileall|assemble\\w*|gradle|gradlew|mvn|make|package|cargo build|go build)([^a-z0-9]|$)"
)

/** Classifies a shell command for resource estimation and result visibility. */
fun taskCategoryForCommand(command: String): TaskCategory = when {
    TEST_COMMAND_HINT.containsMatchIn(command) -> TaskCategory.TEST
    BUILD_COMMAND_HINT.containsMatchIn(command) -> TaskCategory.BUILD
    else -> TaskCategory.RUN
}

// ---- Command tool inference (conservative) ----

private val WRAPPERS = setOf("timeout", "nice", "nohup", "env", "command", "stdbuf")
private val TOOL_FOR_COMMAND: Map<String, Set<String>> = mapOf(
    "node" to setOf("node"),
    "npm" to setOf("node", "npm"),
    "npx" to setOf("node", "npm"),
    "pnpm" to setOf("node", "pnpm"),
    "yarn" to setOf("node", "yarn"),
    "bun" to setOf("node", "bun"),
    "python" to setOf("python"),
    "python3" to setOf("python3"),
    "pip" to setOf("pip"),
    "pip3" to setOf("pip3"),
    "git" to setOf("git"),
    "java" to setOf("java"),
    "javac" to setOf("java", "javac"),
    "gradle" to setOf("java", "gradle"),
    "cargo" to setOf("cargo", "rustc"),
    "rustc" to setOf("rustc"),
    "go" to setOf("go"),
    "mvn" to setOf("java", "mvn"),
    "make" to setOf("make"),
    "cmake" to setOf("cmake"),
    "gcc" to setOf("gcc"),
    "clang" to setOf("clang"),
    "zip" to setOf("zip"),
    "unzip" to setOf("unzip"),
    "proot-distro" to setOf("proot-distro"),
    "opencode" to setOf("opencode"),
    "apt" to setOf("apt"),
    "apt-get" to setOf("apt-get"),
    "dpkg" to setOf("dpkg"),
    "adb" to setOf("adb"),
)

fun requiredToolsForCommand(command: String): Set<String> {
    if (command.isBlank() || command.contains('\u0000')) return emptySet()
    val out = linkedSetOf<String>()
    for (segment in command.split(Regex("[;&|\\n]+"))) {
        val tokens = segment.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        var i = 0
        while (i < tokens.size && Regex("^[A-Za-z_][A-Za-z0-9_]*=.*$").matches(tokens[i])) i++
        while (i < tokens.size) {
            val raw = tokens[i].trim('"', '\'')
            if (raw in WRAPPERS) {
                i++
                if (raw == "timeout" && i < tokens.size && Regex("^[0-9]+[smh]?$").matches(tokens[i])) i++
                if (raw == "nice" && i < tokens.size && tokens[i] == "-n" && i + 1 < tokens.size) i += 2
                continue
            }
            if (raw == "sh" || raw == "bash" || raw == "dash") {
                val next = tokens.getOrNull(i + 1)?.trim('"', '\'')
                if (next != null && (next.endsWith("gradlew") || next.endsWith("gradlew.sh"))) out += "java"
                break
            }
            val name = raw.substringAfterLast('/')
            if (name == "gradlew") { out += "java"; break }
            val mapped = TOOL_FOR_COMMAND[name]
            if (mapped != null) out += mapped
            break
        }
    }
    return out
}

// ---- Central execution router ----

object ExecutionRouter {
    val NATIVE_CATEGORIES = setOf(
        TaskCategory.FILE_BROWSE, TaskCategory.FILE_READ, TaskCategory.FILE_WRITE,
        TaskCategory.METADATA, TaskCategory.SNAPSHOT, TaskCategory.APP_OPERATION,
    )
    val DEBIAN_ONLY_TOOLS = setOf("apt", "apt-get", "dpkg", "systemd")
    val APPROVAL_CATEGORIES = setOf(
        TaskCategory.FILE_WRITE, TaskCategory.GIT, TaskCategory.BUILD, TaskCategory.TEST,
        TaskCategory.RUN, TaskCategory.DIAGNOSTIC, TaskCategory.TOOLCHAIN,
        TaskCategory.OPENCODE, TaskCategory.ENVIRONMENT_SETUP,
    )

    fun estimateFor(category: TaskCategory, requiredTools: Set<String>): ResourceEstimate {
        if (category in NATIVE_CATEGORIES) return ResourceEstimate()
        val hasJvm = requiredTools.any { it in setOf("java", "gradle", "mvn", "android-sdk") }
        val hasHeavy = hasJvm || requiredTools.any { it in setOf("cargo", "rustc", "go", "cmake") }
        return when (category) {
            TaskCategory.GIT -> ResourceEstimate(ramMb = 64, storageMb = 16)
            TaskCategory.BUILD -> when {
                hasJvm -> ResourceEstimate(ramMb = 2048, storageMb = 1024, heavy = true)
                hasHeavy -> ResourceEstimate(ramMb = 1024, storageMb = 512, heavy = true)
                else -> ResourceEstimate(ramMb = 512, storageMb = 256, heavy = true)
            }
            TaskCategory.TEST -> when {
                hasJvm -> ResourceEstimate(ramMb = 1536, storageMb = 768, heavy = true)
                hasHeavy -> ResourceEstimate(ramMb = 768, storageMb = 256, heavy = true)
                else -> ResourceEstimate(ramMb = 384, storageMb = 128, heavy = false)
            }
            TaskCategory.RUN -> if (hasJvm) ResourceEstimate(ramMb = 1024, storageMb = 256, heavy = true) else ResourceEstimate(ramMb = 256, storageMb = 64)
            TaskCategory.OPENCODE -> ResourceEstimate(ramMb = 256, storageMb = 64)
            TaskCategory.DIAGNOSTIC, TaskCategory.TOOLCHAIN -> ResourceEstimate(ramMb = 32)
            else -> ResourceEstimate(ramMb = 128, storageMb = 32)
        }
    }

    private fun validatedTools(request: ExecutionRequest, inferred: Set<String>): Pair<Set<String>, String?> {
        val all = linkedSetOf<String>()
        for (tool in request.requiredTools + inferred) {
            if (!SAFE_NAME.matches(tool)) return emptySet<String>() to "Invalid required tool name."
            all += tool
        }
        if (request.requiresAndroidSdk) all += "android-sdk"
        return all to null
    }

    private fun resourceWarnings(estimate: ResourceEstimate, snapshot: CapabilitySnapshot): List<String> {
        val out = mutableListOf<String>()
        if (estimate.ramMb > 0) {
            val available = snapshot.availableRamMb
            if (available == null) {
                if (estimate.heavy) out += "Available memory could not be measured before this heavy task."
            } else if (available < estimate.ramMb) {
                out += "Insufficient memory: about ${estimate.ramMb} MB needed, ${available} MB available."
            }
        }
        if (estimate.storageMb > 0) {
            val available = snapshot.availableStorageMb
            if (available == null) {
                if (estimate.heavy) out += "Available storage could not be measured before this heavy task."
            } else if (available < estimate.storageMb) {
                out += "Insufficient storage: about ${estimate.storageMb} MB needed, ${available} MB available."
            }
        }
        if (estimate.heavy && snapshot.runningJobs > 0) {
            out += "${snapshot.runningJobs} other job(s) are running; this heavy task may be slow."
        }
        return out
    }

    private fun blocked(
        target: ExecutionTarget, reason: String, required: List<String>, missing: List<String>,
        warnings: List<String>, estimate: ResourceEstimate, notes: List<String>, blockedReason: String,
    ) = ExecutionPlan(
        target = target, reason = reason, requiredTools = required, missingTools = missing,
        resourceWarnings = warnings, needsApproval = true, setupRequired = missing.any { it != "workspace" },
        setupItems = missing.filter { it != "workspace" }, ready = false,
        blockedReason = blockedReason, resourceEstimate = estimate, notes = notes,
    )

    /**
     * Pure routing policy. The AI's requested target is never trusted; native operations stay
     * Android-native, CLI tasks use Termux, and Debian PRoot is selected only for a genuine
     * requirement (or a verified missing-in-Termux fallback to an already installed Debian).
     */
    fun plan(request: ExecutionRequest, snapshot: CapabilitySnapshot): ExecutionPlan {
        val notes = mutableListOf<String>()
        validateProjectDirectory(request.projectDirectory)?.let { error ->
            return blocked(
                if (request.category in NATIVE_CATEGORIES) ExecutionTarget.ANDROID_NATIVE else ExecutionTarget.TERMUX,
                "Request was rejected before choosing an environment.", emptyList(), emptyList(), emptyList(),
                ResourceEstimate(), notes, error,
            )
        }
        if (!SAFE_NAME.matches(request.operation)) {
            return blocked(
                if (request.category in NATIVE_CATEGORIES) ExecutionTarget.ANDROID_NATIVE else ExecutionTarget.TERMUX,
                "Request was rejected before choosing an environment.", emptyList(), emptyList(), emptyList(),
                ResourceEstimate(), notes, "Invalid operation name.",
            )
        }
        if (request.command.contains('\u0000')) {
            return blocked(
                if (request.category in NATIVE_CATEGORIES) ExecutionTarget.ANDROID_NATIVE else ExecutionTarget.TERMUX,
                "Request was rejected before choosing an environment.", emptyList(), emptyList(), emptyList(),
                ResourceEstimate(), notes, "Command contains an invalid character.",
            )
        }
        if (!snapshot.diagnosticsValid) {
            return blocked(
                if (request.category in NATIVE_CATEGORIES) ExecutionTarget.ANDROID_NATIVE else ExecutionTarget.TERMUX,
                "Environment capabilities could not be verified.", emptyList(), listOf("diagnostics"), emptyList(),
                ResourceEstimate(), notes, "Capability diagnostics are unavailable; nothing was executed.",
            )
        }

        val inferred = if (request.command.isNotBlank()) requiredToolsForCommand(request.command) else emptySet()
        val (requiredSet, toolError) = validatedTools(request, inferred)
        if (toolError != null) {
            return blocked(
                if (request.category in NATIVE_CATEGORIES) ExecutionTarget.ANDROID_NATIVE else ExecutionTarget.TERMUX,
                "Request was rejected before choosing an environment.", emptyList(), emptyList(), emptyList(),
                ResourceEstimate(), notes, toolError,
            )
        }
        val native = request.category in NATIVE_CATEGORIES
        val debianToolHit = requiredSet.any { it in DEBIAN_ONLY_TOOLS }
        val explicitDebian = !native && (request.debianNeeded || debianToolHit)
        val genuineDebian = explicitDebian && (debianToolHit || request.debianReason.isNotBlank())
        val requested = request.requestedTarget

        if (request.debianNeeded && request.debianReason.isBlank() && !debianToolHit) {
            notes += "Debian PRoot request rejected: a specific reason is required."
        }
        if (requested == ExecutionTarget.DEBIAN_PROOT && !genuineDebian) {
            notes += "Debian PRoot request rejected: this task has no genuine Debian-only requirement."
        }

        var target: ExecutionTarget
        var reason: String
        if (native) {
            target = ExecutionTarget.ANDROID_NATIVE
            val tools = emptyList<String>()
            val missing = if (request.requiresWorkspace && !snapshot.workspaceAvailable) listOf("workspace") else emptyList()
            reason = if (requested != null && requested != ExecutionTarget.ANDROID_NATIVE) {
                "Native project operation stays on Android-native; the requested ${requested.name} environment is not needed."
            } else "Handled by PalmForge's existing native project operations; no CLI toolchain is needed."
            if (requested != null && requested != ExecutionTarget.ANDROID_NATIVE) {
                notes += "Environment choice overridden by local policy: native operation cannot run in ${requested.name}."
            }
            val estimate = request.resourceEstimate ?: estimateFor(request.category, emptySet())
            val warnings = resourceWarnings(estimate, snapshot)
            if (missing.isNotEmpty()) {
                return blocked(target, reason, tools, missing, warnings, estimate, notes,
                    "Cannot run native operation: project workspace is not available in Termux.")
            }
            return ExecutionPlan(
                target = target, reason = reason, requiredTools = tools, missingTools = emptyList(),
                resourceWarnings = warnings,
                needsApproval = request.needsConfirmation || warnings.isNotEmpty() || request.category == TaskCategory.FILE_WRITE,
                resourceEstimate = estimate, notes = notes,
            )
        }

        // CLI task: decide between Termux and Debian PRoot.
        if (native.not() && requested == ExecutionTarget.ANDROID_NATIVE) {
            notes += "Android-native request rejected for a CLI task; local policy requires a CLI environment."
        }
        val missingInTermux = requiredSet.filter { tool ->
            if (tool == "android-sdk") !snapshot.androidSdkAvailable else !snapshot.hasTool(tool)
        }
        val debianCanServeAll = requiredSet.isNotEmpty() && requiredSet.all { tool ->
            if (tool == "android-sdk") snapshot.androidSdkAvailable else snapshot.hasDebianTool(tool)
        }
        val fallbackDebian = !genuineDebian && request.allowDebianFallback && snapshot.termuxInstalled &&
            snapshot.termuxPermission && snapshot.debianAvailable && missingInTermux.isNotEmpty() && debianCanServeAll
        val useDebian = genuineDebian || fallbackDebian
        if (fallbackDebian) {
            notes += "Termux is missing ${missingInTermux.joinToString(", ")}; the existing Debian PRoot reports those tools available."
        }
        if (requested == ExecutionTarget.TERMUX && fallbackDebian) {
            notes += "Requested Termux environment overridden because the required tools are missing there."
        }

        val requiredList = requiredSet.sorted()
        val missing = mutableListOf<String>()
        val setupItems = mutableListOf<String>()

        if (useDebian) {
            target = ExecutionTarget.DEBIAN_PROOT
            reason = when {
                genuineDebian && request.debianReason.isNotBlank() -> request.debianReason.trim()
                genuineDebian && debianToolHit -> "Requires Debian-only system tools (${requiredSet.filter { it in DEBIAN_ONLY_TOOLS }.joinToString(", ")})."
                else -> "Required tools are missing in Termux but already exist in the installed Debian PRoot (${missingInTermux.joinToString(", ")})."
            }
            if (!snapshot.termuxInstalled) { missing += "termux"; setupItems += "Termux is not installed" }
            else if (!snapshot.termuxPermission) { missing += "termux.permission"; setupItems += "Termux RUN_COMMAND permission is not granted" }
            if (!snapshot.prootDistroInstalled) { missing += "proot-distro"; setupItems += "proot-distro is not installed" }
            if (!snapshot.debianInstalled) { missing += "debian-rootfs"; setupItems += "Debian PRoot root filesystem is not installed" }
            if (request.requiresWorkspace && !snapshot.workspaceAvailable) missing += "workspace"
            for (tool in requiredList) {
                if (tool == "android-sdk") {
                    if (!snapshot.androidSdkAvailable) { missing += tool; setupItems += "Android SDK is not available" }
                } else if (!snapshot.hasDebianTool(tool)) {
                    missing += tool
                    setupItems += "$tool is not verified in Debian"
                }
            }
            if (requested != null && requested != ExecutionTarget.DEBIAN_PROOT && !fallbackDebian) {
                notes += "Requested ${requested.name} environment overridden: Debian PRoot is genuinely required."
            }
        } else {
            target = ExecutionTarget.TERMUX
            reason = when {
                requested == ExecutionTarget.DEBIAN_PROOT -> "Debian PRoot is not required for this task; Termux handles the CLI work locally."
                requested == ExecutionTarget.ANDROID_NATIVE -> "CLI task needs a shell environment; routed to Termux after local validation."
                else -> "CLI task runs in Termux using installed tools and workspaces."
            }
            if (!snapshot.termuxInstalled) { missing += "termux"; setupItems += "Termux is not installed" }
            else if (!snapshot.termuxPermission) { missing += "termux.permission"; setupItems += "Termux RUN_COMMAND permission is not granted" }
            if (request.requiresWorkspace && !snapshot.workspaceAvailable) missing += "workspace"
            for (tool in requiredList) {
                if (tool == "android-sdk") {
                    if (!snapshot.androidSdkAvailable) { missing += tool; setupItems += "Android SDK is not available" }
                } else if (!snapshot.hasTool(tool)) {
                    missing += tool
                    setupItems += "$tool is not installed in Termux"
                }
            }
        }

        val estimate = request.resourceEstimate ?: estimateFor(request.category, requiredSet)
        val warnings = resourceWarnings(estimate, snapshot)
        val ready = missing.isEmpty()
        val blockedReason = if (ready) "" else "Missing required dependencies: ${missing.distinct().joinToString(", ")}. Nothing was installed automatically."
        return ExecutionPlan(
            target = target,
            reason = reason,
            requiredTools = requiredList,
            missingTools = missing.distinct(),
            resourceWarnings = warnings,
            needsApproval = request.needsConfirmation || warnings.isNotEmpty() || target == ExecutionTarget.DEBIAN_PROOT ||
                request.category in APPROVAL_CATEGORIES,
            setupRequired = missing.any { it != "workspace" },
            setupItems = setupItems.distinct(),
            ready = ready,
            blockedReason = blockedReason,
            resourceEstimate = estimate,
            notes = notes.distinct(),
        )
    }

    /** Formats the plan for a visible result panel without exposing any credential. */
    fun approvalLabel(plan: ExecutionPlan, actionLabel: String): String = buildString {
        appendLine(actionLabel)
        plan.summaryLines().forEach { appendLine(it) }
        if (plan.blockedReason.isNotBlank()) appendLine(plan.blockedReason)
    }
}

/** Small pure helper used by job history and Resume for all supported execution states. */
object JobLifecycle {
    const val QUEUED = "queued"
    const val RUNNING = "running"
    const val SUCCEEDED = "succeeded"
    const val FAILED = "failed"
    const val CANCELLED = "cancelled"
    const val INTERRUPTED = "interrupted"

    fun terminal(status: String, ok: Boolean, cancelled: Boolean): String = when {
        cancelled && !ok -> CANCELLED
        ok -> SUCCEEDED
        status == INTERRUPTED -> INTERRUPTED
        else -> FAILED
    }
}
