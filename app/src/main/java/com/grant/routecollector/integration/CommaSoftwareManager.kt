package com.grant.routecollector.integration

import android.content.Context
import android.os.SystemClock
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.jcraft.jsch.*
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.net.ssl.HttpsURLConnection

internal object CommaUpdatePolicy {
    const val branch = "feature/drivebuddy-telemetry-db"
    // Exactly one reviewed transition from Grant's installed db checkout.
    // The package contains the read-only bridge, a separate venv launcher and CI.
    // No other non-bridge paths are allowed, including the Comma home screen.
    const val pairedBase = "9b214d7d76a6761c22ef731c0bf9aaa072cc1b07"
    const val pairedTarget = "204d26a5a3b98d4b5823d5975a37c3c6da82c54b"
    const val pairedLauncherBlob = "3cfd6a45cf0a457d08bd3a42b4d215580d2e3909"
    const val pairedWorkflowBlob = "f7298804210eb2285f20ed8f83f35d663aa813ee"
    fun isPairedTransition(installed: String, target: String): Boolean =
        installed == pairedBase && target == pairedTarget

    // Fail closed: a later candidate may change bridge files only. The one
    // exceptional transition must match both pinned commits and both reviewed
    // blob hashes, and must not touch any other path.
    fun verifyUpdateScope(installed: String, target: String): String {
        require(shaPattern.matches(installed) && shaPattern.matches(target))
        val dollar = '$'
        val review = if (isPairedTransition(installed, target)) """
            test "$dollar(git rev-parse HEAD)" = "$pairedBase" &&
            test "$target" = "$pairedTarget" &&
            test "$dollar(git rev-parse "${target}:openpilot/system/manager/process_config.py")" = "$pairedLauncherBlob" &&
            test "$dollar(git rev-parse "${target}:.github/workflows/drivebuddy-shadow-validation.yml")" = "$pairedWorkflowBlob" &&
            git diff --quiet HEAD "$target" -- . ':!openpilot/drivebuddy_shadow/**' ':!openpilot/system/manager/process_config.py' ':!.github/workflows/drivebuddy-shadow-validation.yml'
        """.trimIndent() else "false"
        return """
            if ! git diff --quiet HEAD "$target" -- . ':!openpilot/drivebuddy_shadow/**'; then
                { $review
                } || { echo "Update touches unapproved files outside the read-only bridge; manual review required"; exit 1; }
            fi
        """.trimIndent()
    }
    const val repo = "https://github.com/fitzgr/openpilot.git"
    val shaPattern = Regex("[0-9a-f]{40}")
    val fingerprintPattern = Regex("SHA256:[A-Za-z0-9+/]{43}")
    // Negotiate one host-key family at a time; keep strict fingerprint pinning.
    val hostKeyAlgorithms = listOf(
        "ssh-ed25519",
        "ecdsa-sha2-nistp256",
        "ecdsa-sha2-nistp384",
        "ecdsa-sha2-nistp521",
        "rsa-sha2-512,rsa-sha2-256",
    )
    fun retryHostKey(matched: Boolean, rejected: Boolean, negotiationFailed: Boolean): Boolean =
        !matched && (rejected || negotiationFailed)

    fun host(endpoint: String): String? = runCatching {
        val uri = URI(endpoint)
        val host = uri.host ?: return@runCatching null
        if (uri.scheme !in setOf("http", "https") || uri.userInfo != null || uri.path != "/v1/advisory") return@runCatching null
        val parts = host.split(".")
        if (parts.size != 4 || parts.any { !it.matches(Regex("[0-9]{1,3}")) }) return@runCatching null
        val n = parts.map { it.toInt() }
        if (n.any { it !in 0..255 }) return@runCatching null
        if (n[0] == 10 || (n[0] == 172 && n[1] in 16..31) || (n[0] == 192 && n[1] == 168)) host else null
    }.getOrNull()
    fun fingerprint(key: ByteArray): String = "SHA256:" +
        Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(key), Base64.NO_WRAP or Base64.NO_PADDING)
    fun candidate(body: JSONObject): String {
        val run = body.getJSONArray("workflow_runs").optJSONObject(0) ?: error("No validation run")
        check(run.optString("head_branch") == branch && run.optString("event") == "push" &&
            run.optJSONObject("head_repository")?.optString("full_name") == "fitzgr/openpilot" &&
            run.optString("status") == "completed" && run.optString("conclusion") == "success") {
            "Latest receiver validation has not passed"
        }
        return run.getString("head_sha").also { require(shaPattern.matches(it)) }
    }
}

internal class CommaSoftwareManager(context: Context) {
    private val prefs = context.getSharedPreferences("comma_ssh_pairing", Context.MODE_PRIVATE)
    private val alias = "drivebuddy-comma-ssh-v1"
    private fun secret(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
    fun publicKey(): String = prefs.getString("public", "").orEmpty()
    fun fingerprint(): String = prefs.getString("fingerprint", "").orEmpty()
    fun generateKey(): String {
        if (publicKey().isNotEmpty()) return publicKey()
        val pair = KeyPair.genKeyPair(JSch(), KeyPair.RSA, 3072)
        try {
            val clear = ByteArrayOutputStream().also { pair.writePrivateKey(it) }.toByteArray()
            try {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, secret())
                val encrypted = cipher.doFinal(clear)
                val public = ByteArrayOutputStream().also { pair.writePublicKey(it, "DriveBuddy-Comma") }.toString("UTF-8").trim()
                check(prefs.edit().putString("private", Base64.encodeToString(encrypted, Base64.NO_WRAP))
                    .putString("iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
                    .putString("public", public).commit())
                return public
            } finally { clear.fill(0) }
        } finally { pair.dispose() }
    }
    private fun privateKey(): ByteArray {
        val encrypted = Base64.decode(prefs.getString("private", null) ?: error("Create SSH key first"), Base64.DEFAULT)
        val iv = Base64.decode(prefs.getString("iv", null) ?: error("Missing SSH key IV"), Base64.DEFAULT)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secret(), GCMParameterSpec(128, iv))
        return cipher.doFinal(encrypted)
    }
    private fun ssh(host: String, pin: String, command: String, timeoutMs: Long = 25_000): String {
        require(CommaUpdatePolicy.fingerprintPattern.matches(pin)) { "Enter verified SHA256 host fingerprint" }
        require(CommaUpdatePolicy.host("http://$host/v1/advisory") == host)
        val client = JSch()
        var matched = false
        var rejected = false
        val observed = linkedSetOf<String>()
        client.setHostKeyRepository(object : HostKeyRepository {
            override fun check(host: String, key: ByteArray): Int {
                val actual = CommaUpdatePolicy.fingerprint(key)
                observed += actual
                if (actual == pin) {
                    matched = true
                    return HostKeyRepository.OK
                }
                rejected = true
                return HostKeyRepository.CHANGED
            }
            override fun add(hostkey: HostKey, ui: UserInfo?) = Unit
            override fun remove(host: String?, type: String?) = Unit
            override fun remove(host: String?, type: String?, key: ByteArray?) = Unit
            override fun getKnownHostsRepositoryID(): String = "DriveBuddy pinned host"
            override fun getHostKey(): Array<HostKey> = emptyArray()
            override fun getHostKey(host: String?, type: String?): Array<HostKey> = emptyArray()
        })
        val key = privateKey()
        try { client.addIdentity("DriveBuddy", key, null, null) } finally { key.fill(0) }
        var session: Session? = null
        try {
            val savedAlgorithm = prefs.getString("host_key_algorithm", null)
                .takeIf { prefs.getString("fingerprint", null) == pin }
            val algorithms = (listOfNotNull(savedAlgorithm) + CommaUpdatePolicy.hostKeyAlgorithms).distinct()
                .filter { it in CommaUpdatePolicy.hostKeyAlgorithms }
            val failures = mutableListOf<String>()
            var lastError: JSchException? = null
            for (algorithm in algorithms) {
                matched = false
                rejected = false
                val attempt = client.getSession("comma", host, 22)
                attempt.setConfig("StrictHostKeyChecking", "yes")
                attempt.setConfig("PreferredAuthentications", "publickey")
                attempt.setConfig("server_host_key", algorithm)
                // Use JSch's lightweight BC implementation instead of Android's JCA EdDSA provider.
                attempt.setConfig("ssh-ed25519", "com.jcraft.jsch.bc.SignatureEd25519")
                attempt.setServerAliveInterval(5_000)
                try {
                    attempt.connect(10_000)
                    check(matched) { "SSH host fingerprint was not verified" }
                    session = attempt
                    prefs.edit().putString("fingerprint", pin).putString("host_key_algorithm", algorithm).apply()
                    break
                } catch (e: JSchException) {
                    attempt.disconnect()
                    lastError = e
                    failures += algorithm + ": " + e.message.orEmpty().take(180)
                    val negotiationFailed = e is JSchAlgoNegoFailException ||
                        e.message.orEmpty().contains("There are not any available sig algorithm", ignoreCase = true)
                    if (!CommaUpdatePolicy.retryHostKey(matched, rejected, negotiationFailed)) throw e
                } catch (e: Exception) {
                    attempt.disconnect()
                    throw e
                }
            }
            val connected = session ?: error(
                "No supported SSH host key matches your verified fingerprint. " +
                    "Observed (unverified): " + observed.joinToString(", ") +
                    ". Attempts: " + failures.joinToString("; ") + ". " +
                    (lastError?.message ?: "No supported host key algorithm")
            )
            val channel = connected.openChannel("exec") as ChannelExec
            val stderr = ByteArrayOutputStream()
            channel.setErrStream(stderr)
            channel.setCommand(command)
            channel.setInputStream(null)
            val input = channel.inputStream
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(4096)
            try {
                channel.connect(10_000)
                val deadline = SystemClock.elapsedRealtime() + timeoutMs
                while (true) {
                    while (input.available() > 0) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        check(output.size() <= 64 * 1024) { "Remote output limit exceeded" }
                    }
                    if (channel.isClosed && input.available() == 0) break
                    check(SystemClock.elapsedRealtime() < deadline) { "SSH timed out; check installed version before retrying" }
                    Thread.sleep(50)
                }
                val text = output.toString("UTF-8").trim()
                check(channel.exitStatus == 0) { (text + "\n" + stderr.toString("UTF-8")).trim().take(2500).ifBlank { "SSH command failed" } }
                return text
            } finally { channel.disconnect() }
        } finally { session?.disconnect(); client.removeAllIdentity() }
    }
    // Require manager offroad state and fresh device/Panda telemetry. Unknown never authorizes installation.
    private val dollar = '$'
    private val offroad = """test "$dollar(cat /data/params/d/IsOffroad 2>/dev/null)" = 1 && /usr/local/venv/bin/python3 -c 'import sys,time,math; from openpilot.cereal import messaging; sm=messaging.SubMaster(["deviceState","pandaStates","carState","selfdriveState"]); [sm.update(500) for _ in range(8)]; p=sm["pandaStates"]; fresh=lambda n: sm.alive[n] and sm.valid[n] and 0 <= time.monotonic()-sm.logMonoTime[n]/1e9 <= 2; native=fresh("deviceState") and fresh("pandaStates") and not sm["deviceState"].started and len(p)>0 and all(str(x.pandaType)!="unknown" for x in p); ignition_off=all(not x.ignitionLine and not x.ignitionCan for x in p); stopped=fresh("carState") and fresh("selfdriveState") and sm["carState"].standstill and math.isfinite(sm["carState"].vEgo) and abs(sm["carState"].vEgo)<0.1 and not sm["selfdriveState"].enabled and not sm["selfdriveState"].active; conflict=(fresh("carState") and (not sm["carState"].standstill or not math.isfinite(sm["carState"].vEgo) or abs(sm["carState"].vEgo)>=0.1)) or (fresh("selfdriveState") and (sm["selfdriveState"].enabled or sm["selfdriveState"].active)); sys.exit(0 if native and not conflict and (ignition_off or stopped) else 1)' && test "$dollar(cat /data/params/d/IsOffroad 2>/dev/null)" = 1"""
    private val cd = "cd /data/openpilot || exit 1; "
    data class Installed(val sha: String, val branch: String, val offroad: Boolean)
    fun inspect(host: String, pin: String): Installed {
        val result = ssh(host, pin, cd + """git rev-parse HEAD && git branch --show-current && if $offroad; then echo OFFROAD; else echo NOT_OFFROAD; fi""")
        val lines = result.lines()
        require(lines.size >= 3 && CommaUpdatePolicy.shaPattern.matches(lines[0])) { "Unexpected Comma version response" }
        prefs.edit().putString("fingerprint", pin).apply()
        return Installed(lines[0], lines[1], lines.last() == "OFFROAD")
    }
    fun validatedCandidate(): String {
        val connection = URL("https://api.github.com/repos/fitzgr/openpilot/actions/workflows/drivebuddy-shadow-validation.yml/runs?branch=${URLEncoder.encode(CommaUpdatePolicy.branch, "UTF-8")}&event=push&per_page=1").openConnection() as HttpsURLConnection
        try {
            connection.connectTimeout = 10_000
            connection.readTimeout = 10_000
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            connection.setRequestProperty("User-Agent", "DriveBuddy-Comma-Manager")
            check(connection.responseCode == 200) { "GitHub validation unavailable (HTTP " + connection.responseCode + ")" }
            return CommaUpdatePolicy.candidate(JSONObject(connection.inputStream.bufferedReader().use { it.readText() }))
        } finally { connection.disconnect() }
    }
    // Download only: no checkout, merge, reboot, or activation. Installation revalidates independently.
    fun prepare(host: String, pin: String, expectedInstalled: String, target: String): String {
        require(CommaUpdatePolicy.shaPattern.matches(expectedInstalled) && CommaUpdatePolicy.shaPattern.matches(target))
        check(validatedCandidate() == target) { "Validation changed; check updates again" }
        val repo = CommaUpdatePolicy.repo
        val branch = CommaUpdatePolicy.branch
        val command = cd + """
            set -e
            test "$dollar(git rev-parse HEAD)" = "$expectedInstalled" || { echo "Installed version changed"; exit 1; }
            GIT_TERMINAL_PROMPT=0 git -c gc.auto=0 fetch --no-tags --no-recurse-submodules $repo refs/heads/$branch
            test "$dollar(git rev-parse FETCH_HEAD)" = "$target" || { echo "Branch changed; check again"; exit 1; }
            test "$dollar(git rev-parse HEAD)" = "$expectedInstalled" || { echo "Installed version changed"; exit 1; }
            echo "Downloaded validated candidate; running version unchanged"
        """.trimIndent()
        return ssh(host, pin, command, 180_000)
    }
    fun install(host: String, pin: String, expectedInstalled: String, target: String): String {
        require(CommaUpdatePolicy.shaPattern.matches(expectedInstalled) && CommaUpdatePolicy.shaPattern.matches(target))
        check(validatedCandidate() == target) { "Validation changed; check updates again" }
        val repo = CommaUpdatePolicy.repo
        val branch = CommaUpdatePolicy.branch
        val command = cd + """
            set -e
            $offroad || { echo "Vehicle must be stationary and native offroad confirmed; if ignition is on, fresh stationary and disengaged telemetry is required"; exit 1; }
            test "$dollar(git rev-parse HEAD)" = "$expectedInstalled" || { echo "Installed version changed"; exit 1; }
            test -z "$dollar(git status --porcelain)" || { echo "Working tree is not clean"; exit 1; }
            GIT_TERMINAL_PROMPT=0 git fetch --no-tags $repo refs/heads/$branch
            test "$dollar(git rev-parse FETCH_HEAD)" = "$target" || { echo "Branch changed; check again"; exit 1; }
            git merge-base --is-ancestor HEAD "$target" || { echo "Not a fast-forward"; exit 1; }
            ${CommaUpdatePolicy.verifyUpdateScope(expectedInstalled, target)}
            $offroad || { echo "Native offroad or stationary safety check failed"; exit 1; }
            test -z "$dollar(git status --porcelain)"
            git -c core.hooksPath=/dev/null merge --ff-only "$target"
            test "$dollar(git rev-parse HEAD)" = "$target"
            git rev-parse HEAD
        """.trimIndent()
        return ssh(host, pin, command, 180_000)
    }
    fun restart(host: String, pin: String): String =
        ssh(host, pin, cd + """$offroad || { echo "Vehicle not confirmed offroad"; exit 1; }; sudo -n reboot""")
}
