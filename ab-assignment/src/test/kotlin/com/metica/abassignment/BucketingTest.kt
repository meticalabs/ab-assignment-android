package com.metica.abassignment

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// Port of the Unity package's Tests/Editor/BucketingTests.cs.
class BucketingTest {

    // Unity: BucketingTests.MatchesPublishedTestVectors
    @Test
    fun `matches published test vectors`() {
        // Generated with Python: int.from_bytes(hashlib.sha256((experiment_id + ":" + user_id).encode()).digest()[:8], "big") % 10000
        val cases = listOf(
            Triple("studio_mygame-20261016-50", "user-0", 465),
            Triple("studio_mygame-20261016-50", "user-1", 253),
            Triple("studio_mygame-20261016-50", "user-2", 2694),
            Triple("studio_mygame-20261016-50", "6c0f2b0e9d6a4f7f8a0c1d2e3f405162", 4221),
            Triple("studio_mygame-20261016-12.5", "user-0", 5302),
            Triple("studio_mygame-20261016-12.5", "user-1", 4056),
            Triple("studio_mygame-20261016-12.5", "6c0f2b0e9d6a4f7f8a0c1d2e3f405162", 7512),
            Triple("studio_mygame-20261016-90", "user-0", 6572),
            Triple("studio_mygame-20261016-90", "user-2", 9362),
            Triple("studio_mygame-20261016-90", "6c0f2b0e9d6a4f7f8a0c1d2e3f405162", 4386),
        )
        for ((experimentId, userId, expectedBucket) in cases) {
            assertEquals("$experimentId / $userId", expectedBucket, Bucketing.bucket(experimentId, userId))
        }
    }

    // Unity: BucketingTests.SplitIsWithinOnePointAndUniform
    @Test
    fun `split is within one point and uniform`() {
        val cases = listOf(
            "studio_mygame-20261016-50" to 5000,
            "studio_mygame-20261016-10" to 1000,
            "studio_mygame-20261016-90" to 9000,
        )
        for ((experimentId, percentageBasisPoints) in cases) {
            val users = 100000
            var metica = 0
            val ranges = IntArray(100)
            for (i in 0 until users) {
                val bucket = Bucketing.bucket(experimentId, "user-$i")
                ranges[bucket / 100]++
                if (Bucketing.groupFor(bucket, percentageBasisPoints) == Group.METICA) {
                    metica++
                }
            }
            val share = 100.0 * metica / users
            assertEquals(experimentId, percentageBasisPoints / 100.0, share, 1.0)

            // Chi-square over 100 equal bucket ranges, 99 degrees of freedom; 148.23 is the p = 0.001 critical value.
            val expected = users / 100.0
            var chiSquare = 0.0
            for (count in ranges) {
                chiSquare += (count - expected) * (count - expected) / expected
            }
            assertTrue("$experimentId chi-square $chiSquare", chiSquare < 148.23)
        }
    }

    // Unity: BucketingTests.EdgesOfTheSplit
    @Test
    fun `edges of the split`() {
        assertEquals("0% puts bucket 0 in Baseline", Group.BASELINE, Bucketing.groupFor(0, 0))
        assertEquals("100% puts bucket 9999 in Metica", Group.METICA, Bucketing.groupFor(9999, 10000))
        assertEquals("12.5%: bucket 1249 is Metica", Group.METICA, Bucketing.groupFor(1249, 1250))
        assertEquals("12.5%: bucket 1250 is Baseline", Group.BASELINE, Bucketing.groupFor(1250, 1250))
        assertEquals("50%: bucket 4999 is Metica", Group.METICA, Bucketing.groupFor(4999, 5000))
        assertEquals("50%: bucket 5000 is Baseline", Group.BASELINE, Bucketing.groupFor(5000, 5000))
    }

    // Unity: BucketingTests.ZeroAndHundredPercentAssignEveryone
    @Test
    fun `zero and hundred percent assign everyone`() {
        for (i in 0 until 1000) {
            val user = "user-$i"
            assertEquals(Group.BASELINE, Bucketing.groupFor(Bucketing.bucket("g-20261016-0", user), 0))
            assertEquals(Group.METICA, Bucketing.groupFor(Bucketing.bucket("g-20261016-100", user), 10000))
        }
    }

    /**
     * What a percentage change 50 -> 90 does to already assigned devices. The shipped rule salts with the full
     * experiment id, so the new id is an independent draw. A salt without the percentage is computed here only to show
     * the difference.
     */
    // Unity: BucketingTests.PercentageChange_FullIdSaltRedrawsEveryone_SaltWithoutPercentageMovesOnlyThresholdBuckets
    @Test
    fun `percentage change - full id salt redraws everyone, salt without percentage moves only threshold buckets`() {
        val oldId = "studio_mygame-20261016-50"
        val newId = "studio_mygame-20261016-90"
        val saltWithoutPercentage = "studio_mygame-20261016"
        var o3MetaToBaseline = 0
        var o2MetaToBaseline = 0
        var o2Moved = 0
        for (i in 0 until 10000) {
            val user = "user-$i"
            val o3Old = Bucketing.groupFor(Bucketing.bucket(oldId, user), 5000)
            val o3New = Bucketing.groupFor(Bucketing.bucket(newId, user), 9000)
            if (o3Old == Group.METICA && o3New == Group.BASELINE) {
                o3MetaToBaseline++
            }
            val o2Bucket = Bucketing.bucket(saltWithoutPercentage, user)
            val o2Old = Bucketing.groupFor(o2Bucket, 5000)
            val o2New = Bucketing.groupFor(o2Bucket, 9000)
            if (o2Old == Group.METICA && o2New == Group.BASELINE) {
                o2MetaToBaseline++
            }
            if (o2Old != o2New) {
                o2Moved++
                assertTrue(
                    "A salt without the percentage moves only buckets between the old and new threshold",
                    o2Bucket in 5000 until 9000
                )
            }
        }
        assertEquals(
            "A salt without the percentage never moves a Metica device to Baseline when the share grows",
            0, o2MetaToBaseline
        )
        assertTrue(o2Moved > 0)
        // The full-id salt is an independent draw: about 10% of the old Metica half lands in Baseline.
        assertTrue(o3MetaToBaseline > 300)
    }
}
