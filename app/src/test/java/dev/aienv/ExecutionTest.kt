package dev.aienv

import java.io.File
import java.nio.file.Files
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class ExecutionTest {
    private fun snapshot(
        termuxInstalled: Boolean = true,
        termuxPermission: Boolean = true,
        workspaceAvailable: Boolean = true,
        tools: Set<String> = setOf("git", "node", "npm", "python3", "java", "gradle"),
        debianTools: Set<String> = setOf("node", "npm", "python3", "git", "apt", "apt-get"),
        proot: Boolean = true,
        debian: Boolean = true,
        sdk: Boolean = false,
        ramMb: Long? = 4096,
        storageMb: Long? = 4096,
        runningJobs: Int = 0,
        diagnosticsValid: Boolean = true,
        inspection: ProjectInspection = ProjectInspection(emptySet()),
    ) = CapabilitySnapshot(
        termuxInstalled = termuxInstalled,
        termuxPermission = termuxPermission,
        workspaceAvailable = workspaceAvailable,
        tools = tools.associateWith { ToolInfo(true, "1.0") },
        prootDistroInstalled = proot,
        debianInstalled = debian,
        debianTools = debianTools.associateWith { ToolInfo(true) },
        androidSdkAvailable = sdk,
        availableRamMb = ramMb,
        availableStorageMb = storageMb,
        runningJobs = runningJobs,
        capturedAt = 1_000,
        diagnosticsValid = diagnosticsValid,
        inspection = inspection,
    )

    private fun request(
        category: TaskCategory,
        operation: String = "run",
        command: String = "",
        requiredTools: Set<String> = emptySet(),
        requestedTarget: ExecutionTarget? = null,
        debianNeeded: Boolean = false,
        debianReason: String = "",
        requiresWorkspace: Boolean = true,
        requiresAndroidSdk: Boolean = false,
        directory: String = "~/projects/demo",
        estimate: ResourceEstimate? = null,
        allowDebianFallback: Boolean = true,
    ) = ExecutionRequest(
        projectId = "p1", projectDirectory = directory, category = category, operation = operation,
        command = command, requiredTools = requiredTools, resourceEstimate = estimate,
        requestedTarget = requestedTarget, debianNeeded = debianNeeded, debianReason = debianReason,
        requiresWorkspace = requiresWorkspace, requiresAndroidSdk = requiresAndroidSdk,
        allowDebianFallback = allowDebianFallback,
    )

    // ---- Routing policy ----

    @Test fun nativeOperationsStayAndroidNativeEvenWhenAnotherTargetIsRequested() {
        val snap = snapshot()
        for (category in listOf(TaskCategory.FILE_BROWSE, TaskCategory.FILE_READ, TaskCategory.METADATA, TaskCategory.SNAPSHOT, TaskCategory.APP_OPERATION)) {
            val plan = ExecutionRouter.plan(request(category, "list", requestedTarget = ExecutionTarget.DEBIAN_PROOT), snap)
            assertEquals(category.name, ExecutionTarget.ANDROID_NATIVE, plan.target)
            assertTrue(plan.ready)
            assertTrue(plan.requiredTools.isEmpty())
            assertTrue(plan.notes.any { it.contains("overridden") })
        }
        val write = ExecutionRouter.plan(request(TaskCategory.FILE_WRITE, "write", requestedTarget = ExecutionTarget.TERMUX), snap)
        assertEquals(ExecutionTarget.ANDROID_NATIVE, write.target)
        assertTrue(write.needsApproval)
    }

    @Test fun nativeOperationHonestlyReportsMissingWorkspace() {
        val plan = ExecutionRouter.plan(request(TaskCategory.FILE_READ, "read"), snapshot(workspaceAvailable = false))
        assertEquals(ExecutionTarget.ANDROID_NATIVE, plan.target)
        assertFalse(plan.ready)
        assertTrue(plan.missingTools.contains("workspace"))
        assertFalse(plan.setupRequired)
    }

    @Test fun cliOperationsSelectTermuxAndListRealTools() {
        val git = ExecutionRouter.plan(request(TaskCategory.GIT, "status", requiredTools = setOf("git")), snapshot())
        assertEquals(ExecutionTarget.TERMUX, git.target)
        assertTrue(git.ready)
        assertEquals(listOf("git"), git.requiredTools)

        val build = ExecutionRouter.plan(request(TaskCategory.BUILD, command = "npm run build"), snapshot())
        assertEquals(ExecutionTarget.TERMUX, build.target)
        assertTrue(build.ready)
        assertEquals(listOf("node", "npm"), build.requiredTools)
        assertTrue(build.needsApproval)
    }

    @Test fun missingTermuxIsReportedNotGuessed() {
        val plan = ExecutionRouter.plan(
            request(TaskCategory.RUN, command = "node server.js"),
            snapshot(termuxInstalled = false, workspaceAvailable = false, tools = emptySet()),
        )
        assertEquals(ExecutionTarget.TERMUX, plan.target)
        assertFalse(plan.ready)
        assertTrue(plan.missingTools.contains("termux"))
        assertTrue(plan.setupRequired)
        assertTrue(plan.blockedReason.contains("Nothing was installed automatically"))
    }

    @Test fun missingTermuxPermissionIsReported() {
        val plan = ExecutionRouter.plan(request(TaskCategory.TEST, command = "npm test"), snapshot(termuxPermission = false))
        assertFalse(plan.ready)
        assertTrue(plan.missingTools.contains("termux.permission"))
    }

    @Test fun missingToolIsReportedAndNeverAutoInstalled() {
        val plan = ExecutionRouter.plan(
            request(TaskCategory.BUILD, command = "npm run build"),
            snapshot(tools = setOf("node"), debianTools = emptySet(), proot = false, debian = false),
        )
        assertEquals(ExecutionTarget.TERMUX, plan.target)
        assertFalse(plan.ready)
        assertTrue(plan.missingTools.contains("npm"))
        assertTrue(plan.setupRequired)
        assertTrue(plan.setupItems.any { it.contains("npm") })
        assertTrue(plan.blockedReason.contains("Nothing was installed automatically"))
    }

    @Test fun debianFallbackRequiresExistingDebianAndAllTools() {
        val fallback = ExecutionRouter.plan(
            request(TaskCategory.BUILD, command = "npm run build"),
            snapshot(tools = setOf("node"), debianTools = setOf("node", "npm")),
        )
        assertEquals(ExecutionTarget.DEBIAN_PROOT, fallback.target)
        assertTrue(fallback.ready)
        assertTrue(fallback.notes.any { it.contains("Termux is missing npm") })
        assertTrue(fallback.needsApproval)

        val notInstalled = ExecutionRouter.plan(
            request(TaskCategory.BUILD, command = "npm run build"),
            snapshot(tools = setOf("node"), debianTools = emptySet(), debian = false),
        )
        assertEquals(ExecutionTarget.TERMUX, notInstalled.target)
        assertFalse(notInstalled.ready)
        assertTrue(notInstalled.missingTools.contains("npm"))
    }

    @Test fun debianWithoutGenuineReasonIsRejected() {
        val plan = ExecutionRouter.plan(
            request(TaskCategory.RUN, command = "node app.js", requestedTarget = ExecutionTarget.DEBIAN_PROOT),
            snapshot(),
        )
        assertEquals(ExecutionTarget.TERMUX, plan.target)
        assertTrue(plan.notes.any { it.contains("no genuine Debian-only requirement") })

        val noReason = ExecutionRouter.plan(
            request(TaskCategory.RUN, command = "node app.js", requestedTarget = ExecutionTarget.DEBIAN_PROOT, debianNeeded = true),
            snapshot(),
        )
        assertEquals(ExecutionTarget.TERMUX, noReason.target)

        val reason = ExecutionRouter.plan(
            request(TaskCategory.RUN, command = "node app.js", debianNeeded = true, debianReason = "Project needs Debian glibc build"),
            snapshot(),
        )
        assertEquals(ExecutionTarget.DEBIAN_PROOT, reason.target)
        assertEquals("Project needs Debian glibc build", reason.reason)
    }

    @Test fun debianOnlySystemToolsSelectDebianAndExplainWhy() {
        val plan = ExecutionRouter.plan(request(TaskCategory.RUN, command = "apt-get update", requiredTools = setOf("apt")), snapshot())
        assertEquals(ExecutionTarget.DEBIAN_PROOT, plan.target)
        assertTrue(plan.ready)
        assertTrue(plan.reason.contains("Debian-only"))
        assertTrue(plan.needsApproval)
    }

    @Test fun missingDebianIsBlockedWithSetupRequiredNotAutoInstalled() {
        val plan = ExecutionRouter.plan(
            request(TaskCategory.RUN, command = "apt-get update"),
            snapshot(debian = false, proot = false, debianTools = emptySet()),
        )
        assertEquals(ExecutionTarget.DEBIAN_PROOT, plan.target)
        assertFalse(plan.ready)
        assertTrue(plan.missingTools.contains("debian-rootfs"))
        assertTrue(plan.setupRequired)
        assertTrue(plan.blockedReason.contains("Nothing was installed automatically"))
    }

    @Test fun resourceWarningsDoNotSilentlyMoveWorkToDebian() {
        val plan = ExecutionRouter.plan(
            request(TaskCategory.BUILD, command = "gradle assembleDebug", requiresAndroidSdk = false),
            snapshot(sdk = true, ramMb = 256, storageMb = 50, runningJobs = 2),
        )
        // gradle is installed in Termux, so Debian must not be selected just because memory is low.
        assertEquals(ExecutionTarget.TERMUX, plan.target)
        assertTrue(plan.ready)
        assertTrue(plan.resourceWarnings.any { it.contains("Insufficient memory") })
        assertTrue(plan.resourceWarnings.any { it.contains("Insufficient storage") })
        assertTrue(plan.resourceWarnings.any { it.contains("other job") })
        assertTrue(plan.needsApproval)
    }

    @Test fun heavyTaskWithUnknownResourcesWarnsHonestly() {
        val plan = ExecutionRouter.plan(
            request(TaskCategory.BUILD, command = "gradle build"),
            snapshot(ramMb = null, storageMb = null),
        )
        assertTrue(plan.ready)
        assertTrue(plan.resourceWarnings.any { it.contains("memory could not be measured") })
        assertTrue(plan.resourceWarnings.any { it.contains("storage could not be measured") })
    }

    @Test fun invalidDiagnosticsBlockExecutionInsteadOfGuessing() {
        val plan = ExecutionRouter.plan(request(TaskCategory.RUN, command = "node app.js"), snapshot(diagnosticsValid = false))
        assertFalse(plan.ready)
        assertTrue(plan.missingTools.contains("diagnostics"))
        assertTrue(plan.blockedReason.contains("nothing was executed", ignoreCase = true))
    }

    @Test fun editorBlockedReasonNamesTermuxProblemsExplicitly() {
        val diag = ExecutionRouter.plan(request(TaskCategory.FILE_WRITE, "efile-write"), snapshot(diagnosticsValid = false))
        assertEquals(
            "Termux is unavailable (disabled or not responding), so the file was not saved.",
            editorBlockedReason(diag, termuxInstalled = true, termuxPermission = true, consequence = "the file was not saved"),
        )
        assertEquals(
            "Termux is not installed, so the file was not opened.",
            editorBlockedReason(diag, termuxInstalled = false, termuxPermission = false, consequence = "the file was not opened."),
        )
        assertEquals(
            "Termux command permission is not granted, so the file was not renamed.",
            editorBlockedReason(diag, termuxInstalled = true, termuxPermission = false, consequence = "the file was not renamed"),
        )
        val noWorkspace = ExecutionRouter.plan(request(TaskCategory.FILE_READ, "efile-read"), snapshot(workspaceAvailable = false))
        assertEquals(noWorkspace.blockedReason, editorBlockedReason(noWorkspace, true, true, "the file was not opened"))
    }

    @Test fun invalidProjectPathsOperationsAndToolsAreRejected() {
        for (bad in listOf("", "/tmp/demo", "~/projects/../other", "~/projects/", "~/projects/Bad", "~/projects/a/b", "~/projects/a\nb", "~/projects/a\\b")) {
            assertNotNull("expected rejected: $bad", validateProjectDirectory(bad))
            val plan = ExecutionRouter.plan(request(TaskCategory.FILE_READ, "read", directory = bad), snapshot())
            assertFalse(plan.ready)
            assertTrue(plan.blockedReason.contains("Invalid", ignoreCase = true) || plan.blockedReason.contains("Project directory", ignoreCase = true))
        }
        assertNull(validateProjectDirectory("~/projects/demo"))
        assertNull(validateProjectDirectory("~/projects/default"))
        assertTrue(validateProjectSlug("demo"))
        assertFalse(validateProjectSlug("../demo"))
        assertFalse(validateProjectSlug("default"))
        assertTrue(validateProjectSlug("default", allowDefault = true))

        val badOp = ExecutionRouter.plan(request(TaskCategory.GIT, "status; rm -rf /"), snapshot())
        assertFalse(badOp.ready)
        assertTrue(badOp.blockedReason.contains("operation", ignoreCase = true))

        val badTool = ExecutionRouter.plan(request(TaskCategory.RUN, "run", requiredTools = setOf("node;rm")), snapshot())
        assertFalse(badTool.ready)
        assertTrue(badTool.blockedReason.contains("tool", ignoreCase = true))

        val nul = ExecutionRouter.plan(request(TaskCategory.RUN, command = "node\u0000app.js"), snapshot())
        assertFalse(nul.ready)
    }

    @Test fun requestedTargetParsingIsExplicitAndConservative() {
        assertEquals(ExecutionTarget.ANDROID_NATIVE, parseRequestedTarget("android-native"))
        assertEquals(ExecutionTarget.TERMUX, parseRequestedTarget("Termux"))
        assertEquals(ExecutionTarget.DEBIAN_PROOT, parseRequestedTarget("debian-proot"))
        assertNull(parseRequestedTarget("cloud"))
        assertNull(parseRequestedTarget(""))
    }

    // ---- Command inference and categories ----

    @Test fun commandToolInferenceIsConservative() {
        assertEquals(setOf("node", "npm"), requiredToolsForCommand("npm run build"))
        assertEquals(setOf("node", "npm"), requiredToolsForCommand("FOO=1 timeout 30 npm test"))
        assertEquals(setOf("java"), requiredToolsForCommand("./gradlew assembleDebug"))
        assertEquals(setOf("java"), requiredToolsForCommand("sh ./gradlew test"))
        assertEquals(setOf("python3"), requiredToolsForCommand("python3 -m unittest discover -v"))
        assertEquals(setOf("git"), requiredToolsForCommand("git status && git push"))
        assertEquals(setOf("zip"), requiredToolsForCommand("/usr/bin/zip -r out.zip ."))
        assertEquals(emptySet<String>(), requiredToolsForCommand("bash -c 'rm -rf /'"))
        assertEquals(emptySet<String>(), requiredToolsForCommand("echo hello"))
        assertEquals(TaskCategory.TEST, taskCategoryForCommand("npm test"))
        assertEquals(TaskCategory.TEST, taskCategoryForCommand("python3 -m unittest discover -v"))
        assertEquals(TaskCategory.BUILD, taskCategoryForCommand("./gradlew assembleDebug"))
        assertEquals(TaskCategory.BUILD, taskCategoryForCommand("cargo build"))
        assertEquals(TaskCategory.RUN, taskCategoryForCommand("node server.js"))
    }

    // ---- Capability diagnostics and cache ----

    @Test fun diagnosticsParserReadsStructuredFactsOnly() {
        fun b64(s: String) = Base64.getEncoder().encodeToString(s.toByteArray())
        val text = listOf(
            "noise before block",
            "PF_DIAG\t1",
            "PF_TERMUX\t1",
            "PF_WORKSPACE\t1",
            "PF_PROOT_DISTRO\t1",
            "PF_DEBIAN\t1",
            "PF_DEBIAN_OPENCODE\t1",
            "PF_ANDROID_SDK\t1",
            "PF_GRADLEW_EXEC\t0",
            "PF_MEM_AVAILABLE_KB\t${2048 * 1024}",
            "PF_STORAGE_AVAILABLE_KB\t${4096 * 1024}",
            "PF_TOOL\tnode\t1\t${b64("v22.1.0\n")}",
            "PF_TOOL\tnpm\t0\t",
            "PF_TOOL\tbad;name\t1\t${b64("x")}",
            "PF_DEBIAN_TOOL\tnpm\t1",
            "PF_FILE\tpackage.json",
            "PF_FILE\tpnpm-lock.yaml",
            "PF_FILE\t../../etc/passwd",
            "PF_PACKAGE_JSON_B64\t${b64("{\"scripts\":{\"test\":\"jest\"}}")}",
            "PF_DIAG_END",
        ).joinToString("\n")
        val d = parseExecutionDiagnostics(text)
        assertNotNull(d)
        d!!
        assertTrue(d.workspaceAvailable)
        assertTrue(d.prootDistroInstalled)
        assertTrue(d.debianInstalled)
        assertTrue(d.androidSdkAvailable)
        assertFalse(d.gradlewExecutable)
        assertEquals(2048L, d.availableRamMb)
        assertEquals(4096L, d.availableStorageMb)
        assertEquals("v22.1.0", d.tools["node"]?.version)
        assertEquals(false, d.tools["npm"]?.installed)
        assertNull(d.tools["bad;name"])
        assertTrue(d.debianTools["npm"]?.installed == true)
        assertTrue(d.debianTools["opencode"]?.installed == true)
        assertEquals(setOf("package.json", "pnpm-lock.yaml"), d.files)
        assertTrue(d.packageJson.contains("jest"))

        assertNull(parseExecutionDiagnostics("PF_DIAG\t1\nPF_WORKSPACE\t1\n"))
        assertNull(parseExecutionDiagnostics("PF_DIAG\t1\nPF_WORKSPACE\t1\n"))
        assertNull(parseExecutionDiagnostics("garbage"))
    }

    @Test fun diagnosticsSnapshotUsesFallbackResourcesWhenMissing() {
        val d = ExecutionDiagnostics(workspaceAvailable = true, files = emptySet(), availableRamMb = null)
        val s = d.toCapabilitySnapshot(true, true, 2, 55, fallbackRamMb = 123, fallbackStorageMb = 456)
        assertEquals(123L, s.availableRamMb)
        assertEquals(456L, s.availableStorageMb)
        assertEquals(2, s.runningJobs)
        assertEquals(55L, s.capturedAt)
    }

    @Test fun capabilityCacheExpiresAndCanBeInvalidated() {
        var now = 1_000L
        val cache = CapabilityCache<String>(ttlMs = 1_000, clock = { now })
        cache.put("a", "one")
        now = 1_500L
        cache.put("b", "two")
        now = 2_000L
        assertEquals("one", cache.get("a"))
        now = 2_001L
        assertNull(cache.get("a"))
        assertNull(cache.ageMs("a"))
        assertEquals("two", cache.get("b"))
        cache.invalidate("b")
        assertNull(cache.get("b"))
        cache.put("a", "again")
        cache.invalidate()
        assertNull(cache.get("a"))
    }

    // ---- Ecosystem detection and profiles ----

    @Test fun detectsAllSupportedEcosystemsAndMultiConfigProjects() {
        val files = setOf(
            "package.json", "pnpm-lock.yaml", "pyproject.toml", "requirements.txt",
            "settings.gradle.kts", "build.gradle.kts", "gradlew",
            "Cargo.toml", "go.mod", "pom.xml", "Makefile", "index.html",
        )
        assertEquals(
            listOf(Ecosystem.NODE, Ecosystem.PYTHON, Ecosystem.GRADLE_ANDROID, Ecosystem.RUST, Ecosystem.GO, Ecosystem.MAVEN, Ecosystem.MAKE, Ecosystem.STATIC_WEB),
            detectEcosystems(files),
        )
        assertTrue(detectEcosystems(emptySet()).isEmpty())
        assertTrue(Ecosystem.NODE in detectEcosystems(setOf("package-lock.json")))
        assertTrue(Ecosystem.NODE in detectEcosystems(setOf("yarn.lock")))
        assertTrue(Ecosystem.NODE in detectEcosystems(setOf("bun.lock")))
        assertTrue(Ecosystem.NODE in detectEcosystems(setOf("bun.lockb")))
    }

    @Test fun nodeProfileUsesDeclaredScriptsAndLockfileManager() {
        val pkg = """{"scripts":{"build":"vite build","test":"jest","start":"node server.js","lint":"eslint .","bad;":"ignored"}}"""
        for ((lock, manager, expected) in listOf(
            Triple("pnpm-lock.yaml", "pnpm", "pnpm run build"),
            Triple("yarn.lock", "yarn", "yarn run build"),
            Triple("bun.lock", "bun", "bun run build"),
            Triple("package-lock.json", "npm", "npm run build"),
        )) {
            val insp = ProjectInspection(setOf("package.json", lock), packageJson = pkg)
            val profile = buildProjectProfile(insp, snapshot(tools = setOf("node", "npm", "pnpm", "yarn", "bun")))
            assertEquals(manager, profile.nodePackageManager)
            assertEquals(expected, profile.firstCommand("build")?.command)
            assertEquals(if (manager == "npm") "npm test" else "$manager run test", profile.firstCommand("test")?.command)
            assertFalse(profile.scripts.contains("bad;"))
            assertTrue(profile.notes.any { it.contains("not installed automatically") })
        }
        val declared = buildProjectProfile(
            ProjectInspection(setOf("package.json"), packageJson = """{"packageManager":"pnpm@9.0.0","scripts":{"test":"jest"}}"""),
            snapshot(),
        )
        assertEquals("pnpm", declared.nodePackageManager)
        assertNull(declared.firstCommand("build"))
        assertTrue(declared.notes.any { it.contains("No build script") })
        val multiple = buildProjectProfile(
            ProjectInspection(setOf("package.json", "package-lock.json", "pnpm-lock.yaml"), packageJson = pkg),
            snapshot(),
        )
        assertEquals("pnpm", multiple.nodePackageManager)
        assertTrue(multiple.notes.any { it.contains("Multiple Node lockfiles") })
    }

    @Test fun nodeProfileNeverOffersFictionalActionsOrUnavailableTools() {
        val insp = ProjectInspection(setOf("package.json"), packageJson = """{"scripts":{"lint":"eslint ."}}""")
        val profile = buildProjectProfile(insp, snapshot())
        assertTrue(profile.commandsFor("build").isEmpty())
        assertTrue(profile.commandsFor("test").isEmpty())
        assertTrue(profile.commandsFor("run").isEmpty())
        assertEquals("npm run lint", profile.firstCommand("lint")?.command)
        assertTrue(profile.notes.any { it.contains("No test script") })

        val noNpm = buildProjectProfile(
            ProjectInspection(setOf("package.json"), packageJson = """{"scripts":{"build":"vite build"}}"""),
            snapshot(tools = setOf("node")),
        )
        assertTrue(noNpm.commandsFor("build").isEmpty())
        assertTrue(noNpm.missingCapabilities.contains("npm"))

        val malformed = buildProjectProfile(
            ProjectInspection(setOf("package.json"), packageJson = "{not json"),
            snapshot(),
        )
        assertTrue(malformed.commands.isEmpty())
        assertTrue(malformed.notes.any { it.contains("could not be parsed") })

        val lockOnly = buildProjectProfile(ProjectInspection(setOf("package-lock.json")), snapshot())
        assertTrue(lockOnly.commands.isEmpty())
        assertTrue(lockOnly.notes.any { it.contains("without package.json") })

        val noTermux = buildProjectProfile(
            ProjectInspection(setOf("package.json"), packageJson = """{"scripts":{"build":"vite build"}}"""),
            snapshot(termuxInstalled = false, workspaceAvailable = false, tools = emptySet()),
        )
        assertTrue(noTermux.commands.isEmpty())
        assertTrue(noTermux.missingCapabilities.contains("termux"))
        assertTrue(noTermux.missingCapabilities.contains("workspace"))
    }

    @Test fun pythonProfileHonestAboutTestsAndTools() {
        val pyproject = buildProjectProfile(ProjectInspection(setOf("pyproject.toml")), snapshot())
        assertEquals("python3 -m compileall .", pyproject.firstCommand("build")?.command)
        assertNull(pyproject.firstCommand("test"))
        assertTrue(pyproject.notes.any { it.contains("No Python tests") })
        assertTrue(pyproject.notes.any { it.contains("not installed automatically") })

        val withTests = buildProjectProfile(
            ProjectInspection(setOf("requirements.txt", "test_python", "main.py")), snapshot(),
        )
        assertEquals("python3 -m unittest discover -v", withTests.firstCommand("test")?.command)
        assertEquals("python3 main.py", withTests.firstCommand("run")?.command)

        val missing = buildProjectProfile(ProjectInspection(setOf("setup.py")), snapshot(tools = setOf("git")))
        assertTrue(missing.commands.isEmpty())
        assertTrue(missing.missingCapabilities.contains("python3"))
    }

    @Test fun gradleAndroidProfileRequiresSdkAndReportsMissingGradle() {
        val androidBuild = """plugins { id("com.android.application") }"""
        val insp = ProjectInspection(
            setOf("settings.gradle.kts", "build.gradle.kts", "gradlew"),
            gradleBuild = androidBuild, gradleSettings = "include(\":app\")", gradlewExecutable = false,
        )
        val missingSdk = buildProjectProfile(insp, snapshot(sdk = false))
        assertTrue(missingSdk.commands.isEmpty())
        assertTrue(missingSdk.missingCapabilities.contains("Android SDK"))
        assertTrue(missingSdk.requiresAndroidSdk)

        val ready = buildProjectProfile(insp, snapshot(sdk = true))
        assertEquals("sh ./gradlew assembleDebug", ready.firstCommand("build")?.command)
        assertEquals("sh ./gradlew test", ready.firstCommand("test")?.command)
        assertTrue(ready.requiresAndroidSdk)

        val executable = buildProjectProfile(insp.copy(gradlewExecutable = true), snapshot(sdk = true))
        assertEquals("./gradlew assembleDebug", executable.firstCommand("build")?.command)

        val noWrapper = buildProjectProfile(
            ProjectInspection(setOf("build.gradle"), gradleBuild = "plugins { id 'java' }"),
            snapshot(tools = setOf("java")),
        )
        assertTrue(noWrapper.commands.isEmpty())
        assertTrue(noWrapper.missingCapabilities.contains("gradle"))
        assertTrue(noWrapper.notes.any { it.contains("No Gradle wrapper") })
        assertFalse(noWrapper.requiresAndroidSdk)

        val withGradle = buildProjectProfile(
            ProjectInspection(setOf("build.gradle"), gradleBuild = "plugins { id 'java' }"),
            snapshot(),
        )
        assertEquals("gradle build", withGradle.firstCommand("build")?.command)
        assertEquals("gradle test", withGradle.firstCommand("test")?.command)
    }

    @Test fun rustGoMavenMakeAndStaticWebProfilesAreDetectedAndHonest() {
        val rust = buildProjectProfile(ProjectInspection(setOf("Cargo.toml")), snapshot(tools = setOf("cargo")))
        assertTrue(rust.commands.isEmpty())
        assertTrue(rust.missingCapabilities.contains("rustc"))
        assertEquals("cargo build", buildProjectProfile(ProjectInspection(setOf("Cargo.toml")), snapshot(tools = setOf("cargo", "rustc"))).firstCommand("build")?.command)

        val go = buildProjectProfile(ProjectInspection(setOf("go.mod")), snapshot(tools = setOf("go")))
        assertEquals("go build ./...", go.firstCommand("build")?.command)
        assertEquals("go test ./...", go.firstCommand("test")?.command)

        val maven = buildProjectProfile(ProjectInspection(setOf("pom.xml")), snapshot(tools = setOf("java", "mvn")))
        assertEquals("mvn package", maven.firstCommand("build")?.command)

        val makeNoTest = buildProjectProfile(ProjectInspection(setOf("Makefile"), makefile = "build:\n\techo hi\n"), snapshot(tools = setOf("make")))
        assertEquals("make", makeNoTest.firstCommand("build")?.command)
        assertNull(makeNoTest.firstCommand("test"))
        assertTrue(makeNoTest.notes.any { it.contains("no test target") })

        val makeWithTest = buildProjectProfile(
            ProjectInspection(setOf("Makefile"), makefile = "test:\n\techo ok\nrun:\n\techo run\n"),
            snapshot(tools = setOf("make")),
        )
        assertEquals("make test", makeWithTest.firstCommand("test")?.command)
        assertEquals("make run", makeWithTest.firstCommand("run")?.command)

        val web = buildProjectProfile(ProjectInspection(setOf("index.html")), snapshot())
        assertEquals(listOf(Ecosystem.STATIC_WEB), web.ecosystems)
        assertTrue(web.commands.isEmpty())
        assertTrue(web.missingCapabilities.isEmpty())

        val empty = buildProjectProfile(ProjectInspection(emptySet()), snapshot())
        assertTrue(empty.ecosystems.isEmpty())
        assertTrue(empty.notes.any { it.contains("No supported project configuration") })
    }

    @Test fun multiEcosystemProfileCombinesCommandsWithoutDuplicates() {
        val insp = ProjectInspection(
            setOf("package.json", "package-lock.json", "requirements.txt"),
            packageJson = """{"scripts":{"build":"tsc","test":"jest"}}""",
        )
        val profile = buildProjectProfile(insp, snapshot())
        assertTrue(Ecosystem.NODE in profile.ecosystems)
        assertTrue(Ecosystem.PYTHON in profile.ecosystems)
        assertTrue(profile.commandsFor("build").any { it.command == "npm run build" })
        assertTrue(profile.commandsFor("build").any { it.command == "python3 -m compileall ." })
        assertTrue(profile.commandsFor("test").any { it.command == "npm test" })
    }

    // ---- Security, approvals, job states, integration ----

    @Test fun approvalsBindEnvironmentAndSetupCanNeverBeRemembered() {
        val base = PermissionRequest(
            app = AppId.CHAT, projectId = "p1", tool = "run", category = "shell",
            target = "npm test", risk = RiskLevel.MEDIUM, cwd = "~/projects/demo", environment = "TERMUX",
        )
        val debian = base.copy(environment = "DEBIAN_PROOT")
        assertNotEquals(base.bindingKey(), debian.bindingKey())
        assertTrue(base.riskExplanation().contains("using TERMUX"))
        assertTrue(debian.riskExplanation().contains("using DEBIAN_PROOT"))
        val setup = base.copy(category = "environment.setup", tool = "install", target = "debian", environment = "")
        assertFalse(canRememberApproval(setup))
        assertTrue(setup.riskExplanation().contains("separate approval"))
        assertTrue(canRememberApproval(base))
    }

    @Test fun jobLifecycleStatesAreDistinctAndResumeReadsThemTruthfully() {
        assertEquals(JobLifecycle.CANCELLED, JobLifecycle.terminal(JobLifecycle.RUNNING, ok = false, cancelled = true))
        assertEquals(JobLifecycle.SUCCEEDED, JobLifecycle.terminal(JobLifecycle.RUNNING, ok = true, cancelled = false))
        assertEquals(JobLifecycle.INTERRUPTED, JobLifecycle.terminal(JobLifecycle.INTERRUPTED, ok = false, cancelled = false))
        assertEquals(JobLifecycle.FAILED, JobLifecycle.terminal(JobLifecycle.RUNNING, ok = false, cancelled = false))

        assertEquals("Succeeded", jobStatusLabel(JobLifecycle.SUCCEEDED))
        assertEquals("Queued", jobStatusLabel(JobLifecycle.QUEUED))
        assertEquals("Running", jobStatusLabel(JobLifecycle.RUNNING))
        assertEquals("Cancelled", jobStatusLabel(JobLifecycle.CANCELLED))
        assertEquals("Interrupted", jobStatusLabel(JobLifecycle.INTERRUPTED))
        assertTrue(jobOutcomeNote(RuntimeJob("j", "project.run", "Demo: run", "p1", JobLifecycle.QUEUED, 0, "", 1, 1)).contains("no result"))
        assertTrue(jobOutcomeNote(RuntimeJob("j2", "project.run", "Demo: run", "p1", JobLifecycle.INTERRUPTED, 0, "", 1, 1)).contains("no result"))

        val interrupted = RuntimeJob(
            "j3", "project.run", "Demo: run", "p1", JobLifecycle.INTERRUPTED, 0,
            "cmd: npm test\nInterrupted", 100, 100, "TERMUX",
        )
        val project = Project("p1", "Demo", "demo-p1")
        val resume = buildProjectResume(project, emptyList(), emptyList(), listOf(interrupted), null)
        assertEquals("j3", resume.latestBuildTestJob?.id)
        assertEquals(listOf("j3"), resume.unresolvedJobs.map { it.id })
        assertTrue(resume.suggestedNextStep.contains("interrupted"))

        val succeeded = interrupted.copy(id = "j4", status = JobLifecycle.SUCCEEDED, detail = "cmd: npm run build\nBuild ok")
        val passed = buildProjectResume(project, emptyList(), emptyList(), listOf(succeeded), null)
        assertTrue(passed.unresolvedJobs.isEmpty())
        assertTrue(jobOutcomeNote(passed.latestBuildTestJob!!).contains("exit code 0"))
    }

    @Test fun routerIsWiredIntoExistingExecutionSurfaces() {
        fun source(path: String) = listOf(File(path), File("app/$path"))
            .firstOrNull { it.isFile }?.readText() ?: error("Missing $path")
        val main = source("src/main/java/dev/aienv/MainActivity.kt")
        assertTrue(main.contains("ExecutionRouter.plan"))
        assertTrue(main.contains("capabilitiesFor("))
        assertTrue(main.contains("capabilityCache.invalidate"))
        assertTrue(main.contains("ShellRisk.classify"))
        assertTrue(main.contains("\"run-debian\""))
        assertTrue(main.contains("environment = plan.target.name"))
        val agent = source("src/main/java/dev/aienv/Agent.kt")
        assertTrue(agent.contains("target: ExecutionTarget = ExecutionTarget.TERMUX"))
        assertTrue(agent.contains("TARGET=§{2:-TERMUX}"))
        assertTrue(agent.contains("Nothing was installed automatically"))
        assertFalse(agent.contains("pkg install"))
        val ui = source("src/main/java/dev/aienv/ProjectUi.kt")
        assertTrue(ui.contains("vm.projectProfiles"))
        assertTrue(ui.contains("Environment: \${result.target}"))
        assertTrue(ui.contains("Missing dependencies:"))
        assertFalse(ui.contains("project.projectType) {\n                        \"node\" -> \"npm test\""))
        val script = source("src/main/assets/project.sh")
        assertTrue(script.contains("diagnostics)"))
        assertTrue(script.contains("run-debian)"))
        assertTrue(script.contains("Nothing was installed automatically"))
    }

    @Test fun projectShDiagnosticsIntegrationDecodesFactsAndDoesNotExecuteProjectConfig() {
        val script = listOf(File("src/main/assets/project.sh"), File("app/src/main/assets/project.sh"))
            .firstOrNull { it.isFile }?.absoluteFile
        assumeTrue("project.sh not found from test working directory", script != null)
        val home = Files.createTempDirectory("pf-exec-diag").toFile()
        try {
            val project = File(home, "projects/demo")
            assertTrue(project.mkdirs())
            File(project, "package.json").writeText(
                """{"name":"demo","scripts":{"build":"touch should-not-exist","test":"touch should-not-exist"}}"""
            )
            File(project, "pnpm-lock.yaml").writeText("lockfileVersion: '9.0'\n")
            File(project, "index.html").writeText("<h1>Demo</h1>\n")
            File(project, "Makefile").writeText("build:\n\ttouch should-not-exist\n")

            val pb = ProcessBuilder("bash", "-c", script!!.readText(), "palmforge", "diagnostics", "demo", "")
            pb.environment()["HOME"] = home.absolutePath
            pb.environment()["PREFIX"] = File(home, "usr").absolutePath
            pb.redirectErrorStream(true)
            val p = pb.start()
            p.outputStream.close()
            val out = p.inputStream.bufferedReader().readText()
            assertTrue("diagnostics timed out", p.waitFor(60, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals(out, 0, p.exitValue())

            val diag = parseExecutionDiagnostics(out)
            assertNotNull("diagnostics did not parse:\n$out", diag)
            diag!!
            assertTrue(diag.workspaceAvailable)
            assertTrue(diag.files.containsAll(setOf("package.json", "pnpm-lock.yaml", "index.html", "Makefile")))
            assertTrue(diag.packageJson.contains("\"demo\""))
            assertTrue(diag.makefile.contains("build:"))
            assertFalse(diag.debianInstalled)
            assertTrue(diag.tools.containsKey("git"))
            assertFalse(File(project, "should-not-exist").exists())
            val profile = buildProjectProfile(diag.inspection(), diag.toCapabilitySnapshot(true, true))
            assertTrue(Ecosystem.NODE in profile.ecosystems)
            assertTrue(Ecosystem.MAKE in profile.ecosystems)
            assertTrue(Ecosystem.STATIC_WEB in profile.ecosystems)
        } finally {
            home.deleteRecursively()
        }
    }
}
