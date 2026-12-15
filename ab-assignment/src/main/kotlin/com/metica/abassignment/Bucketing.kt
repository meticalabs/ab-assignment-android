package com.metica.abassignment

import java.security.MessageDigest

/**
 * bucket = uint64_be(SHA256(UTF8(bucketing_experiment_id + ":" + user_id))[0..8]) % 10000
 * group  = bucket < metica_percentage_bp ? METICA : BASELINE
 */
internal object Bucketing {
    const val BUCKET_COUNT = 10000

    fun bucket(bucketingExperimentId: String, userId: String): Int {
        val input = DotNetText.utf8("$bucketingExperimentId:$userId")
        val hash = MessageDigest.getInstance("SHA-256").digest(input)
        var value: ULong = 0u
        for (i in 0 until 8) {
            value = (value shl 8) or (hash[i].toUByte().toULong())
        }
        return (value % BUCKET_COUNT.toULong()).toInt()
    }

    fun groupFor(bucket: Int, meticaPercentageBasisPoints: Int): Group {
        if (bucket < meticaPercentageBasisPoints) {
            return Group.METICA
        }
        return Group.BASELINE
    }
}
