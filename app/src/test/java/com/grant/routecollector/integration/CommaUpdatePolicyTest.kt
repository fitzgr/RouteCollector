package com.grant.routecollector.integration

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CommaUpdatePolicyTest {
    @Test fun bundledEd25519VerifierAcceptsValidAndRejectsTamperedSignatures() {
        val privateKey = org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters(java.security.SecureRandom())
        val message = "Drive Buddy SSH host key".toByteArray()
        val signer = org.bouncycastle.crypto.signers.Ed25519Signer()
        signer.init(true, privateKey)
        signer.update(message, 0, message.size)
        val raw = signer.generateSignature()
        val algorithm = "ssh-ed25519".toByteArray(Charsets.US_ASCII)
        val signature = java.nio.ByteBuffer.allocate(4 + algorithm.size + 4 + raw.size)
            .putInt(algorithm.size).put(algorithm).putInt(raw.size).put(raw).array()
        fun verify(data: ByteArray): Boolean {
            val verifier = com.jcraft.jsch.bc.SignatureEd25519()
            verifier.init()
            verifier.setPubKey(privateKey.generatePublicKey().encoded)
            verifier.update(data)
            return verifier.verify(signature)
        }
        assertTrue(verify(message))
        assertFalse(verify("tampered".toByteArray()))
    }

    @Test fun hostKeyRetriesNeverBypassPinOrRetryAuthentication() {
        assertTrue(CommaUpdatePolicy.retryHostKey(false, true, false))
        assertTrue(CommaUpdatePolicy.retryHostKey(false, false, true))
        assertFalse(CommaUpdatePolicy.retryHostKey(true, false, false))
        assertFalse(CommaUpdatePolicy.retryHostKey(true, true, true))
        assertFalse(CommaUpdatePolicy.retryHostKey(false, false, false))
        assertEquals("ssh-ed25519", CommaUpdatePolicy.hostKeyAlgorithms.first())
        assertTrue(CommaUpdatePolicy.hostKeyAlgorithms.none { it.split(",").contains("ssh-rsa") })
    }

    @Test fun onlyPrivateIpv4ReceiverHostsAreAllowed() {
        assertEquals("10.217.130.59", CommaUpdatePolicy.host("http://10.217.130.59:8765/v1/advisory"))
        listOf("http://8.8.8.8/v1/advisory", "http://localhost/v1/advisory",
            "http://foo@10.1.2.3/v1/advisory", "http://10.1.2.3/other", "http://172.32.1.1/v1/advisory").forEach {
            assertNull(CommaUpdatePolicy.host(it))
        }
    }
    @Test fun onlySuccessfulExpectedWorkflowRunProvidesCandidate() {
        val sha = "a".repeat(40)
        val run = JSONObject().put("head_branch", CommaUpdatePolicy.branch).put("event", "push")
            .put("head_repository", JSONObject().put("full_name", "fitzgr/openpilot"))
            .put("status", "completed").put("conclusion", "success").put("head_sha", sha)
        val body = JSONObject().put("workflow_runs", org.json.JSONArray().put(run))
        assertEquals(sha, CommaUpdatePolicy.candidate(body))
        for (value in listOf("failure", "cancelled", "neutral")) {
            run.put("conclusion", value)
            assertTrue(runCatching { CommaUpdatePolicy.candidate(body) }.isFailure)
        }
    }

    @Test fun pairedLauncherExceptionRequiresExactlyReviewedInstalledAndTargetCommits() {
        val base = CommaUpdatePolicy.pairedBase
        val target = CommaUpdatePolicy.pairedTarget
        val unrelated = "a".repeat(40)
        assertTrue(CommaUpdatePolicy.isPairedTransition(base, target))
        assertFalse(CommaUpdatePolicy.isPairedTransition(unrelated, target))
        assertFalse(CommaUpdatePolicy.isPairedTransition(base, unrelated))
        assertFalse(CommaUpdatePolicy.isPairedTransition(target, target))
        val scope = CommaUpdatePolicy.verifyUpdateScope(base, target)
        assertTrue(scope.contains(CommaUpdatePolicy.pairedLauncherBlob))
        assertTrue(scope.contains(CommaUpdatePolicy.pairedWorkflowBlob))
        assertTrue(scope.contains("':!openpilot/system/manager/process_config.py'"))
        assertFalse(scope.contains("':!openpilot/selfdrive/"))
        assertFalse(scope.contains("':!openpilot/selfdrive/ui/mici/layouts/home.py'"))
        val otherScope = CommaUpdatePolicy.verifyUpdateScope(unrelated, target)
        assertFalse(otherScope.contains(CommaUpdatePolicy.pairedLauncherBlob))
        assertFalse(otherScope.contains("':!openpilot/system/manager/process_config.py'"))
        assertTrue(otherScope.contains("{ false"))
    }

    @Test fun updateScopeRejectsNonShaArguments() {
        assertTrue(runCatching { CommaUpdatePolicy.verifyUpdateScope("HEAD", CommaUpdatePolicy.pairedTarget) }.isFailure)
        assertTrue(runCatching { CommaUpdatePolicy.verifyUpdateScope(CommaUpdatePolicy.pairedBase, "main") }.isFailure)
    }

    @Test fun candidateRejectsOtherBranchesEvenIfValidated() {
        val run = JSONObject().put("head_branch", "feature/drivebuddy-live-vehicle-stream").put("event", "push")
            .put("head_repository", JSONObject().put("full_name", "fitzgr/openpilot"))
            .put("status", "completed").put("conclusion", "success").put("head_sha", CommaUpdatePolicy.pairedTarget)
        val body = JSONObject().put("workflow_runs", org.json.JSONArray().put(run))
        assertTrue(runCatching { CommaUpdatePolicy.candidate(body) }.isFailure)
        run.put("head_branch", CommaUpdatePolicy.branch)
        assertEquals(CommaUpdatePolicy.pairedTarget, CommaUpdatePolicy.candidate(body))
        run.put("head_repository", JSONObject().put("full_name", "other/openpilot"))
        assertTrue(runCatching { CommaUpdatePolicy.candidate(body) }.isFailure)
    }
}
