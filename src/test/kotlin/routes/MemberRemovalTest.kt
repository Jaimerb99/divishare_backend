package com.jrb.routes

import com.jrb.support.addMembers
import com.jrb.support.api
import com.jrb.support.assertRejected
import com.jrb.support.newUser
import com.jrb.support.newWorld
import com.jrb.support.runTestApp
import io.ktor.http.HttpMethod
import kotlin.test.Test

class MemberRemovalTest {

    @Test
    fun `a member who did not create the group cannot remove another member`() = runTestApp {
        val w = newWorld()
        val third = newUser("third")
        addMembers(w.owner, w.groupId, third)

        val res = api(HttpMethod.Delete, "/groups/${w.groupId}/members/${w.ownerRef}", w.member)

        assertRejected(res.status, "Only the creator removes people")
    }

    @Test
    fun `the creator cannot remove themself`() = runTestApp {
        val w = newWorld()

        val res = api(HttpMethod.Delete, "/groups/${w.groupId}/members/${w.ownerRef}", w.owner)

        assertRejected(res.status, "Leaving is done through the leave action")
    }
}
