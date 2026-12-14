package com.barelyhuman.kamal.assistant

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PermissionPolicyTest {
    @Test fun `always allow skips approval until web taint`() = runTest {
        var asked = 0
        val policy = PermissionPolicy(
            approver = { _, _ -> asked++; Decision.Allow },
            alwaysAllow = { true },
        )
        val write = FakeWrite()
        assertEquals(Decision.Allow, policy.check(write, Args(mapOf("path" to "a.txt", "content" to "x"))))
        assertEquals(0, asked)
        policy.taint.mark()
        assertEquals(Decision.Allow, policy.check(write, Args(mapOf("path" to "a.txt", "content" to "y"))))
        assertEquals(1, asked)
    }

    @Test fun `taint re-asks for web tools too`() = runTest {
        var asked = 0
        val policy = PermissionPolicy(
            approver = { _, _ -> asked++; Decision.Deny() },
            alwaysAllow = { true },
        )
        policy.taint.mark()
        val web = FakeWeb()
        assertTrue(policy.check(web, Args(mapOf("query" to "x"))) is Decision.Deny)
        assertEquals(1, asked)
    }
}