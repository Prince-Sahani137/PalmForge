package dev.aienv

/**
 * Conservative, syntax-aware shell risk classification. It is a review aid, not a sandbox:
 * anything it cannot parse or does not recognise is treated as HIGH so the user is asked.
 */
object ShellRisk {
    private val HIGH_WORDS = setOf(
        "sudo", "su", "doas", "mkfs", "dd", "fdisk", "parted", "wipefs", "shred",
        "shutdown", "reboot", "halt", "poweroff", "mount", "umount", "insmod", "rmmod",
        "modprobe", "termux-setup-storage", "termux-reload-settings", "eval", "exec",
    )
    private val HIGH_CMD = setOf(
        "pkg", "apt", "apt-get", "dpkg", "pip", "pip3", "npm", "pnpm", "yarn", "gem", "cargo", "go",
        "chmod", "chown", "chgrp", "kill", "pkill", "killall", "ssh", "scp", "rsync", "nc", "ncat",
        "socat", "awk", "gawk", "mawk", "make", "cmake", "docker", "podman", "adb", "fastboot",
        "crontab", "at", "systemctl", "service", "iptables", "nft",
    )
    private val LOW_CMD = setOf(
        "ls", "ll", "la", "dir", "cat", "head", "tail", "less", "more", "pwd", "wc", "grep", "egrep",
        "fgrep", "rg", "which", "whereis", "type", "stat", "file", "du", "df", "ps", "top", "free",
        "uname", "whoami", "id", "date", "cal", "printenv", "sort", "uniq", "cut", "tr", "diff", "cmp",
        "tree", "realpath", "dirname", "basename", "echo", "printf", "test", "true", "false", "sleep",
        "clear", "history", "find", "env", "command", "time", "nohup", "nice", "timeout", "stdbuf",
        "xargs", "node", "python", "python3", "java", "gradle", "git", "jq", "column", "nl", "rev",
        "tac", "seq", "yes", "base64", "md5sum", "sha256sum", "sha1sum", "readlink", "getconf",
    )
    private val MEDIUM_CMD = setOf(
        "mkdir", "rmdir", "touch", "cp", "mv", "ln", "tee", "tar", "zip", "unzip", "gzip", "gunzip",
        "sed", "curl", "wget", "bash", "sh", "zsh", "dash", "ksh", "source", ".", "git", "find",
        "node", "python", "python3", "java", "gradle", "tee",
    )
    private val SHELLS = setOf("sh", "bash", "zsh", "dash", "ksh", "ash", "fish")
    private val CONTROL_WORDS = setOf("if", "then", "elif", "else", "fi", "for", "while", "until", "do", "done", "case", "esac", "function", "select")
    private val DANGEROUS_PATHS = setOf("/", "/*", "~", "~/", "~/*", "\$HOME", "\${HOME}", "\$HOME/", "\$HOME/*", "..", "../", "*", "./*")
    private val READONLY_GIT = setOf(
        "status", "diff", "log", "show", "rev-parse", "ls-files", "ls-tree", "blame", "grep", "describe",
        "shortlog", "cat-file", "rev-list", "merge-base", "name-rev", "check-ignore", "check-attr",
        "diff-tree", "whatchanged", "for-each-ref", "count-objects", "fsck", "version", "help",
    )
    private val DESTRUCTIVE_GIT = setOf("push", "reset", "clean", "filter-branch", "update-ref", "rm", "mv", "restore")
    private val READONLY_PKG_SUB = setOf(
        "list", "ls", "search", "show", "info", "view", "outdated", "audit", "why", "explain", "freeze",
        "check", "env", "version", "help", "policy", "depends", "rdepends", "prohibits", "files",
    )
    private val MUTATING_PKG_SUB = setOf(
        "install", "add", "remove", "uninstall", "purge", "upgrade", "update", "dist-upgrade",
        "full-upgrade", "autoremove", "autoclean", "clean", "build", "rebuild", "unpack", "configure",
        "publish", "link", "unlink", "dlx", "exec", "create", "init", "run-script", "install-local",
    )

    data class Result(val risk: RiskLevel, val reason: String)

    private class ParseException(message: String) : Exception(message)

    private sealed class Part
    private data class Word(val text: String, val quoted: Boolean, val raw: String) : Part()
    private data class Op(val text: String) : Part()

    private fun lex(input: String): List<Part> {
        val out = mutableListOf<Part>()
        val sb = StringBuilder()
        var raw = StringBuilder()
        var quoted = false
        var started = false
        var quote: Char? = null
        var i = 0
        val s = input
        fun flush() {
            if (started) {
                out += Word(sb.toString(), quoted, raw.toString())
                sb.clear(); raw.clear(); quoted = false; started = false
            }
        }
        while (i < s.length) {
            val c = s[i]
            if (quote == '\'') {
                if (c == '\'') { quote = null; raw.append(c); i++ }
                else { sb.append(c); raw.append(c); i++ }
                continue
            }
            if (quote == '"') {
                if (c == '"') { quote = null; raw.append(c); i++ ; continue }
                if (c == '\\' && i + 1 < s.length) {
                    val n = s[i + 1]
                    if (n in "\"\\$`") { sb.append(n) } else { sb.append('\\').append(n) }
                    raw.append(c).append(n); i += 2; continue
                }
                if (c == '`' || (c == '$' && i + 1 < s.length && s[i + 1] == '(')) {
                    throw ParseException("command substitution")
                }
                sb.append(c); raw.append(c); i++; continue
            }
            when {
                c == '\'' || c == '"' -> { quote = c; quoted = true; raw.append(c); started = true; i++ }
                c == '\\' -> {
                    if (i + 1 >= s.length) throw ParseException("trailing escape")
                    val n = s[i + 1]
                    if (n == '\n') { i += 2; continue } // line continuation
                    started = true; sb.append(n); raw.append(c).append(n); i += 2
                }
                c == '$' && i + 1 < s.length && s[i + 1] == '(' -> throw ParseException("command substitution")
                c == '`' -> throw ParseException("command substitution")
                c == '#' && !started -> {
                    while (i < s.length && s[i] != '\n') i++
                }
                c == ';' || c == '\n' || c == '(' || c == ')' || c == '{' || c == '}' -> {
                    flush()
                    if (c == '(' || c == ')' || c == '{' || c == '}') throw ParseException("grouping")
                    out += Op(c.toString()); i++
                }
                c == '&' || c == '|' -> {
                    flush()
                    when {
                        c == '&' && i + 1 < s.length && s[i + 1] == '&' -> { out += Op("&&"); i += 2 }
                        c == '|' && i + 1 < s.length && s[i + 1] == '|' -> { out += Op("||"); i += 2 }
                        c == '|' && i + 1 < s.length && s[i + 1] == '&' -> { out += Op("|&"); i += 2 }
                        c == '&' && i + 1 < s.length && s[i + 1] == '>' -> {
                            flush(); out += Op("&>"); i += 2
                            if (i < s.length && s[i] == '>') { out[out.lastIndex] = Op("&>>"); i++ }
                        }
                        else -> { out += Op(c.toString()); i++ }
                    }
                }
                c == '>' || c == '<' -> {
                    // A leading fd number belongs to the redirection (2>, 1>>), not the command.
                    if (started && !quoted && sb.all { it.isDigit() } && sb.isNotEmpty()) { sb.clear(); raw.clear(); started = false }
                    flush()
                    val op = when {
                        c == '>' && i + 1 < s.length && s[i + 1] == '>' -> { i += 2; ">>" }
                        c == '>' && i + 1 < s.length && s[i + 1] == '|' -> { i += 2; ">|" }
                        c == '>' && i + 1 < s.length && s[i + 1] == '&' -> { i += 2; ">&" }
                        c == '<' && i + 1 < s.length && s[i + 1] == '<' -> throw ParseException("here-document")
                        c == '<' && i + 1 < s.length && s[i + 1] == '>' -> throw ParseException("process substitution")
                        else -> { i++; c.toString() }
                    }
                    out += Op(op)
                }
                c.isWhitespace() -> { flush(); i++ }
                else -> { started = true; sb.append(c); raw.append(c); i++ }
            }
        }
        if (quote != null) throw ParseException("unclosed quote")
        flush()
        // Redirection operators consume the following word; reject missing targets.
        for (idx in out.indices) {
            val p = out[idx]
            if (p is Op && p.text in setOf(">", ">>", ">|", "&>", "&>>", ">&", "<")) {
                if (idx + 1 >= out.size || out[idx + 1] !is Word) throw ParseException("missing redirection target")
            }
        }
        return out
    }

    private fun splitCommands(parts: List<Part>): Pair<List<List<Word>>, List<Op>> {
        val commands = mutableListOf<List<Word>>()
        val ops = mutableListOf<Op>()
        var cur = mutableListOf<Word>()
        for (p in parts) {
            when (p) {
                is Word -> cur += p
                is Op -> {
                    ops += p
                    if (p.text in setOf(";", "&&", "||", "|", "|&", "&", "\n")) {
                        if (cur.isNotEmpty()) { commands += cur; cur = mutableListOf() }
                    }
                }
            }
        }
        if (cur.isNotEmpty()) commands += cur
        return commands to ops
    }

    /** Returns command words and redirection destinations for one simple command. */
    private fun commandParts(words: List<Word>, redirectsIn: List<Word>): Pair<List<Word>, List<Pair<String, Word>>> {
        val args = mutableListOf<Word>()
        val redirects = mutableListOf<Pair<String, Word>>()
        var i = 0
        while (i < words.size) {
            val w = words[i]
            if (!w.quoted && w.text in setOf(">", ">>", ">|", "&>", "&>>", ">&", "<")) {
                if (i + 1 >= words.size) throw ParseException("missing redirection target")
                redirects += w.text to words[i + 1]
                i += 2
            } else args += w
        }
        return args to redirects
    }

    /** The parser keeps redirection ops between words, so rebuild annotated simple commands. */
    private fun parseSimple(parts: List<Part>): Pair<List<Simple>, List<String>> {
        val simples = mutableListOf<Simple>()
        val connectors = mutableListOf<String>()
        var curWords = mutableListOf<Word>()
        var pendingRedirect: String? = null
        var i = 0
        fun finish() {
            if (pendingRedirect != null) throw ParseException("missing redirection target")
            if (curWords.isNotEmpty()) simples += buildSimple(curWords.toList())
            curWords = mutableListOf()
        }
        while (i < parts.size) {
            when (val p = parts[i]) {
                is Word -> {
                    val r = pendingRedirect
                    if (r != null) {
                        curWords += Word(p.text, p.quoted, "REDIR:$r")
                        pendingRedirect = null
                    } else curWords += p
                    i++
                }
                is Op -> {
                    if (pendingRedirect != null) throw ParseException("missing redirection target")
                    when (p.text) {
                        in setOf(">", ">>", ">|", "&>", "&>>", ">&", "<") -> {
                            if (i + 1 >= parts.size || parts[i + 1] !is Word) throw ParseException("missing redirection target")
                            pendingRedirect = p.text
                            i++
                        }
                        in setOf(";", "&&", "||", "|", "|&", "&", "\n") -> {
                            finish(); connectors += p.text; i++
                        }
                        else -> throw ParseException("unsupported operator")
                    }
                }
            }
        }
        finish()
        return simples to connectors
    }

    private data class Simple(val args: List<Word>, val redirects: List<Pair<String, Word>>) {
        val text: String get() = args.joinToString(" ") { it.raw }
    }

    private fun buildSimple(words: List<Word>): Simple {
        val args = mutableListOf<Word>()
        val redirects = mutableListOf<Pair<String, Word>>()
        for (w in words) {
            if (w.raw.startsWith("REDIR:")) {
                val op = w.raw.removePrefix("REDIR:")
                redirects += op to w
            } else args += w
        }
        return Simple(args, redirects)
    }

    fun assess(command: String, cwd: String = "", depth: Int = 0): Result {
        val trimmed = command.trim()
        if (trimmed.isEmpty()) return Result(RiskLevel.LOW, "empty command")
        if (depth > 3) return Result(RiskLevel.HIGH, "nested command")
        val parts = try { lex(trimmed) } catch (e: ParseException) {
            return Result(RiskLevel.HIGH, "unsupported shell syntax (${e.message})")
        }
        val (simples, connectors) = try { parseSimple(parts) } catch (e: ParseException) {
            return Result(RiskLevel.HIGH, "unsupported shell syntax (${e.message})")
        }
        if (simples.isEmpty()) return Result(RiskLevel.HIGH, "empty or incomplete command")
        var risk = RiskLevel.LOW
        var reason = ""
        fun raise(r: RiskLevel, why: String) {
            if (r.ordinal > risk.ordinal) { risk = r; reason = why }
        }
        val cmdNames = simples.mapNotNull { s ->
            val a = s.args.dropWhile { it.text.matches(Regex("^[A-Za-z_][A-Za-z0-9_]*=.*")) }
            a.firstOrNull()?.text?.substringAfterLast('/')
        }
        for (idx in simples.indices) {
            val s = simples[idx]
            val (r, why) = assessSimple(s, cwd, depth, cmdNames)
            raise(r, why)
            for ((op, target) in s.redirects) {
                if (op in setOf(">", ">>", ">|", "&>", "&>>", ">&")) {
                    when {
                        isDangerousPath(target.text) -> raise(RiskLevel.HIGH, "redirect to dangerous path: ${target.text}")
                        target.text.startsWith("/") || target.text.startsWith("~") || ".." in target.text.split('/') ->
                            raise(RiskLevel.HIGH, "redirect outside working directory: ${target.text}")
                        else -> raise(RiskLevel.MEDIUM, "output redirection")
                    }
                } else {
                    raise(RiskLevel.LOW, "input redirection")
                }
            }
        }
        // A download piped into an interpreter is classic curl|sh. Also catch any pipe into a shell.
        if (connectors.any { it == "|" || it == "|&" }) {
            val hasDownload = cmdNames.any { it in setOf("curl", "wget", "fetch") }
            val hasShell = cmdNames.any { it in SHELLS || it == "python" || it == "python3" || it == "node" || it == "perl" || it == "ruby" }
            if (hasDownload && hasShell) raise(RiskLevel.HIGH, "download piped into an interpreter")
            if (connectors.any { it == "|&" }) raise(RiskLevel.MEDIUM, "pipe")
        }
        if (risk == RiskLevel.LOW) reason = "read-only inspection"
        return Result(risk, reason)
    }

    fun classify(command: String, cwd: String = ""): RiskLevel = assess(command, cwd).risk

    private fun isDangerousPath(path: String): Boolean {
        val p = path.trim()
        return p in DANGEROUS_PATHS || p.startsWith("/system") || p.startsWith("/data") ||
            p.startsWith("/vendor") || p.startsWith("/proc") || p.startsWith("/sys") || p == "~" || p == "~/."
    }

    private fun stripEnv(args: List<Word>): List<Word> =
        args.dropWhile { it.text.matches(Regex("^[A-Za-z_][A-Za-z0-9_]*=.*")) }

    private fun optionTokens(args: List<Word>): List<String> = args.map { it.text }

    private fun hasAny(args: List<Word>, vararg needles: String) = args.any { it.text in needles }

    private fun assessSimple(simple: Simple, cwd: String, depth: Int, allNames: List<String>): Result {
        val words = stripEnv(simple.args)
        if (words.isEmpty()) return Result(RiskLevel.LOW, "assignment only")
        var cmd = words[0].text.substringAfterLast('/')
        var rest = words.drop(1)
        // Wrapper commands: inspect the wrapped command rather than treating the wrapper as harmless.
        if (cmd in setOf("env", "command", "time", "nohup", "nice", "timeout", "stdbuf", "builtin")) {
            var i = 0
            var optionsDone = false
            while (i < rest.size) {
                val t = rest[i].text
                if (!optionsDone) {
                    if (t == "--") { optionsDone = true; i++; continue }
                    if (cmd == "env" && t.matches(Regex("^[A-Za-z_][A-Za-z0-9_]*=.*"))) { i++; continue }
                    if (t.startsWith("-")) {
                        val needsArg = when (cmd) {
                            "env" -> t in setOf("-u", "-C", "-S")
                            "nice" -> t == "-n"
                            "timeout" -> t in setOf("-s", "-k", "--signal", "--kill-after")
                            "stdbuf" -> t in setOf("-i", "-o", "-e")
                            else -> false
                        }
                        i++
                        if (needsArg && i < rest.size) i++
                        continue
                    }
                    if (cmd == "timeout") {
                        // timeout [OPTIONS] DURATION COMMAND
                        if (t.matches(Regex("^[0-9]+(\\.[0-9]+)?[smhd]?$"))) {
                            optionsDone = true; i++; continue
                        }
                        return Result(RiskLevel.HIGH, "timeout without a valid duration")
                    }
                    optionsDone = true
                }
                break
            }
            if (i >= rest.size) {
                if (cmd == "env" || cmd == "command" || cmd == "time") return Result(RiskLevel.LOW, "wrapper without command")
                if (cmd == "timeout") return Result(RiskLevel.HIGH, "timeout without command")
                return Result(RiskLevel.MEDIUM, "wrapper command")
            }
            rest = rest.drop(i)
            cmd = rest[0].text.substringAfterLast('/')
            val inner = Simple(listOf(Word(cmd, false, rest[0].raw)) + rest.drop(1), simple.redirects)
            return assessSimple(inner, cwd, depth, allNames)
        }
        if (cmd in CONTROL_WORDS) return Result(RiskLevel.HIGH, "shell control structure")
        if (cmd in HIGH_WORDS) return Result(RiskLevel.HIGH, "privileged or destructive command: $cmd")
        if (cmd in setOf("sudo", "su", "doas")) return Result(RiskLevel.HIGH, "privilege escalation")
        if (cmd in SHELLS) {
            val harmless = rest.isNotEmpty() && rest[0].text in setOf("--version", "-V", "--help", "-h")
            if (harmless) return Result(RiskLevel.LOW, "version/help")
            val cIdx = rest.indexOfFirst { it.text == "-c" || (it.text.startsWith("-") && !it.text.startsWith("--") && it.text.drop(1).contains('c')) }
            if (cIdx >= 0 && cIdx + 1 < rest.size) {
                val inner = rest[cIdx + 1].text
                val r = assess(inner, cwd, depth + 1)
                return if (r.risk == RiskLevel.LOW) Result(RiskLevel.MEDIUM, "shell -c: ${r.reason}") else r.copy(reason = "shell -c: ${r.reason}")
            }
            return Result(RiskLevel.MEDIUM, "shell executes commands")
        }
        if (cmd == "source" || cmd == ".") return Result(RiskLevel.MEDIUM, "sources a script")
        if (cmd == "eval") return Result(RiskLevel.HIGH, "eval executes arbitrary text")
        if (cmd == "rm") return assessRm(rest)
        if (cmd == "find") return assessFind(rest)
        if (cmd == "xargs") return assessXargs(rest, cwd, depth)
        if (cmd == "git") return assessGit(rest)
        if (cmd in setOf("pkg", "apt", "apt-get", "dpkg", "pip", "pip3", "npm", "pnpm", "yarn", "gem", "cargo", "go")) return assessPackage(cmd, rest)
        if (cmd in HIGH_CMD) {
            val harmless = rest.isNotEmpty() && rest[0].text in setOf("--version", "-v", "-V", "version", "--help", "-h")
            if (harmless) return Result(RiskLevel.LOW, "version/help")
            if (cmd in setOf("kill", "pkill", "killall")) return Result(RiskLevel.HIGH, "process termination")
            if (cmd in setOf("ssh", "scp", "rsync", "nc", "ncat", "socat", "curl", "wget")) return Result(RiskLevel.MEDIUM, "network/remote command")
            return Result(RiskLevel.HIGH, "high-risk command: $cmd")
        }
        if (cmd in setOf("curl", "wget")) return Result(RiskLevel.MEDIUM, "network fetch")
        if (cmd in setOf("chmod", "chown", "chgrp")) return Result(RiskLevel.HIGH, "changes permissions/ownership")
        if (cmd in setOf("tar", "unzip", "zip", "gzip", "gunzip")) {
            if (rest.any { isDangerousPath(it.text) }) return Result(RiskLevel.HIGH, "archive targets a dangerous path")
            return Result(RiskLevel.MEDIUM, "archive operation")
        }
        if (cmd in setOf("cp", "mv", "ln", "tee", "mkdir", "rmdir", "touch", "sed")) {
            if (rest.any { isDangerousPath(it.text) && cmd != "mkdir" && cmd != "touch" }) return Result(RiskLevel.HIGH, "operates on a dangerous path")
            if (cmd in setOf("cp", "mv") && rest.any { it.text.startsWith("/") || it.text.startsWith("~") || ".." in it.text.split('/') })
                return Result(RiskLevel.HIGH, "mutates outside working directory")
            return Result(RiskLevel.MEDIUM, "file state change")
        }
        if (cmd in setOf("node", "python", "python3", "java", "gradle")) {
            val harmless = rest.isNotEmpty() && rest[0].text in setOf("--version", "-v", "-V", "--help", "-h", "version")
            if (harmless) return Result(RiskLevel.LOW, "version/help")
            return Result(RiskLevel.MEDIUM, "runs project code")
        }
        if (cmd in setOf("ps", "top", "free", "uname", "whoami", "id", "date", "cal", "printenv", "pwd")) return Result(RiskLevel.LOW, "read-only")
        if (cmd in LOW_CMD) {
            if (rest.any { isDangerousPath(it.text) } && cmd in setOf("cat", "head", "tail", "less", "more", "wc", "stat", "file"))
                return Result(RiskLevel.LOW, "reads a path")
            return Result(RiskLevel.LOW, "read-only")
        }
        if (cmd in MEDIUM_CMD) return Result(RiskLevel.MEDIUM, "state-changing command")
        return Result(RiskLevel.MEDIUM, "unknown command asks for approval")
    }

    private fun assessRm(args: List<Word>): Result {
        val opts = args.filter { !it.quoted && it.text.startsWith("-") }.map { it.text }
        val targets = args.filter { it.quoted || !it.text.startsWith("-") }
        val recursive = opts.any { it == "--recursive" || it == "-R" || (it.startsWith("-") && !it.startsWith("--") && 'r' in it.drop(1)) }
        val force = opts.any { it == "--force" || (it.startsWith("-") && !it.startsWith("--") && 'f' in it.drop(1)) }
        if (targets.isEmpty()) return Result(RiskLevel.HIGH, "rm without a clear target")
        if (targets.any { isDangerousPath(it.text) }) return Result(RiskLevel.HIGH, "deletes a dangerous path: ${targets.joinToString(" ") { it.text }}")
        if (recursive || force) return Result(RiskLevel.HIGH, "recursive/forced deletion")
        return Result(RiskLevel.MEDIUM, "deletes files")
    }

    private fun assessFind(args: List<Word>): Result {
        val texts = args.map { it.text }
        val execIdx = texts.indexOfFirst { it in setOf("-exec", "-execdir", "-ok", "-okdir") }
        if (execIdx >= 0) {
            val inner = texts.drop(execIdx + 1).takeWhile { it != ";" && it != "+" }
            if (inner.isNotEmpty()) {
                val r = classify(inner.joinToString(" ") { if (it.any { c -> c.isWhitespace() }) "'${it.replace("'", "'\\''")}'" else it })
                return if (r == RiskLevel.LOW) Result(RiskLevel.HIGH, "find executes a command") else Result(RiskLevel.HIGH, "find executes a command: $r")
            }
            return Result(RiskLevel.HIGH, "find executes a command")
        }
        if (texts.any { it in setOf("-delete", "-fprint", "-fprint0", "-fprintf", "-fls") }) {
            return Result(RiskLevel.HIGH, "find deletes or writes files")
        }
        if (texts.any { isDangerousPath(it) }) return Result(RiskLevel.HIGH, "find targets a dangerous path")
        return Result(RiskLevel.LOW, "find without delete/exec")
    }

    private fun assessXargs(args: List<Word>, cwd: String, depth: Int): Result {
        var i = 0
        while (i < args.size) {
            val t = args[i].text
            if (t == "--") { i++; break }
            if (t.startsWith("-")) {
                if (t in setOf("-I", "-n", "-P", "-L", "-s", "-d", "-E", "-a")) i++
                i++; continue
            }
            break
        }
        if (i >= args.size) return Result(RiskLevel.MEDIUM, "xargs executes commands")
        val inner = args.drop(i)
        val cmd = inner[0].text.substringAfterLast('/')
        if (cmd in SHELLS || cmd == "rm" || cmd == "find" || cmd == "git" || cmd in HIGH_CMD || cmd in HIGH_WORDS) {
            return Result(RiskLevel.HIGH, "xargs runs $cmd")
        }
        return Result(RiskLevel.MEDIUM, "xargs executes ${if (cmd.isEmpty()) "a command" else cmd}")
    }

    private fun assessGit(args: List<Word>): Result {
        val texts = args.map { it.text }
        val sub = texts.firstOrNull { !it.startsWith("-") } ?: return Result(RiskLevel.LOW, "git without subcommand")
        val subArgs = texts.dropWhile { it != sub }.drop(1)
        if (texts.any { it in setOf("-c", "--exec-path", "--namespace", "--work-tree", "--git-dir") }) {
            return Result(RiskLevel.HIGH, "git option can redirect repository operations")
        }
        if (sub in DESTRUCTIVE_GIT) {
            if (sub == "push") return Result(RiskLevel.HIGH, "git push publishes changes")
            if (sub == "reset" && ("--hard" in subArgs || "--keep" in subArgs || "--merge" in subArgs)) return Result(RiskLevel.HIGH, "git reset discards work")
            if (sub == "clean") return Result(RiskLevel.HIGH, "git clean deletes untracked files")
            if (sub == "filter-branch" || sub == "update-ref") return Result(RiskLevel.HIGH, "git history/reference rewrite")
            return Result(RiskLevel.HIGH, "git $sub changes or discards files")
        }
        if (sub in READONLY_GIT) return Result(RiskLevel.LOW, "read-only git $sub")
        if (sub == "branch") {
            val mutating = subArgs.any { it == "-d" || it == "-D" || it == "-m" || it == "-M" || it == "-c" || it == "-C" || it == "-f" || it == "--delete" || it == "--move" || it == "--copy" || it == "--force" || it == "--edit-description" || it == "--unset-upstream" || it == "--set-upstream-to" }
            return if (mutating) Result(RiskLevel.HIGH, "git branch mutation/deletion") else Result(RiskLevel.LOW, "read-only git branch")
        }
        if (sub == "tag") {
            val mutating = subArgs.any { it == "-d" || it == "--delete" || it == "-a" || it == "-s" || it == "-f" || it == "--force" || it == "--create-reflog" }
            return if (mutating) Result(RiskLevel.HIGH, "git tag mutation/deletion") else Result(RiskLevel.LOW, "read-only git tag")
        }
        if (sub == "remote") {
            val mutating = subArgs.any { it in setOf("add", "remove", "rm", "rename", "set-url", "set-head", "set-branches", "prune", "update") }
            return if (mutating) Result(RiskLevel.MEDIUM, "git remote changes configuration") else Result(RiskLevel.LOW, "read-only git remote")
        }
        if (sub == "config") {
            val readOnly = subArgs.any { it in setOf("--get", "--get-all", "--get-regexp", "--list", "-l", "--show-origin") } && subArgs.size <= 2
            return if (readOnly) Result(RiskLevel.LOW, "read-only git config") else Result(RiskLevel.MEDIUM, "git config changes settings")
        }
        if (sub == "stash") {
            val action = subArgs.firstOrNull()
            return if (action == null || action in setOf("list", "show")) Result(RiskLevel.LOW, "read-only git stash") else Result(RiskLevel.MEDIUM, "git stash changes state")
        }
        if (sub in setOf("checkout", "switch", "restore", "commit", "add", "merge", "rebase", "cherry-pick", "revert", "am", "apply", "pull", "fetch", "clone", "init", "mv", "rm", "gc", "submodule", "worktree", "notes", "reflog")) {
            return Result(RiskLevel.MEDIUM, "git $sub changes state")
        }
        if (sub in setOf("rm", "mv")) return Result(RiskLevel.HIGH, "git $sub alters files")
        return Result(RiskLevel.MEDIUM, "unrecognised git subcommand")
    }

    private fun assessPackage(cmd: String, args: List<Word>): Result {
        val texts = args.map { it.text }
        val sub = texts.firstOrNull { !it.startsWith("-") } ?: ""
        if (texts.any { it in setOf("--version", "-v", "-V", "version", "--help", "-h", "help") } && sub in setOf("", "version", "help")) {
            return Result(RiskLevel.LOW, "version/help")
        }
        if (sub in READONLY_PKG_SUB) {
            if (cmd in setOf("npm", "pnpm", "yarn") && texts.any { it == "fix" }) return Result(RiskLevel.HIGH, "$cmd $sub fix changes dependencies")
            return Result(RiskLevel.LOW, "read-only $cmd $sub")
        }
        if (cmd in setOf("pkg", "apt", "apt-get", "dpkg")) {
            if (sub in MUTATING_PKG_SUB || sub == "full-upgrade") return Result(RiskLevel.HIGH, "system package manager: $cmd $sub")
            return Result(RiskLevel.HIGH, "system package manager command")
        }
        if (cmd in setOf("pip", "pip3")) {
            if (sub in setOf("install", "uninstall", "download", "wheel")) return Result(RiskLevel.HIGH, "pip $sub changes packages")
            return Result(RiskLevel.MEDIUM, "pip command")
        }
        if (cmd in setOf("npm", "pnpm", "yarn")) {
            if (sub in MUTATING_PKG_SUB) return Result(RiskLevel.HIGH, "$cmd $sub changes packages")
            if (sub in setOf("test", "start", "run", "build", "lint", "dev", "pack", "publish")) return Result(RiskLevel.MEDIUM, "$cmd $sub runs project scripts")
            return Result(RiskLevel.MEDIUM, "$cmd command")
        }
        if (cmd == "gem") {
            if (sub in setOf("install", "uninstall", "update", "cleanup")) return Result(RiskLevel.HIGH, "gem $sub changes gems")
            return Result(RiskLevel.MEDIUM, "gem command")
        }
        if (cmd == "cargo") {
            if (sub in setOf("install", "uninstall", "publish", "yank", "login")) return Result(RiskLevel.HIGH, "cargo $sub changes system/registry")
            return Result(RiskLevel.MEDIUM, "cargo $sub runs or builds code")
        }
        if (cmd == "go") {
            if (sub in setOf("install", "get", "clean", "env", "telemetry")) return Result(RiskLevel.HIGH, "go $sub changes system/environment")
            return Result(RiskLevel.MEDIUM, "go $sub runs or builds code")
        }
        return Result(RiskLevel.MEDIUM, "package command")
    }
}
