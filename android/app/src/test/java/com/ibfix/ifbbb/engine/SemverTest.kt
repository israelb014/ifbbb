package com.ibfix.ifbbb.engine

import org.junit.Assert.assertTrue
import org.junit.Test

class SemverTest {
    @Test fun semver() {
        assertTrue(Semver.newer("v1.0.0", "0.0.0-dev"))
        assertTrue(Semver.newer("v1.2.10", "1.2.9"))
        assertTrue(!Semver.newer("v1.2.0", "1.2.0"))
        assertTrue(!Semver.newer("v1.1.9", "1.2.0"))
        assertTrue(Semver.newer("1.2.0", "1.2.0-rc1"))
    }
}
