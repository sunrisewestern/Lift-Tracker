package com.lifttracker.app.domain

import org.json.JSONObject
import kotlin.math.roundToInt

enum class BodySex(val label: String) {
    UNSPECIFIED("Not set"),
    MALE("Male"),
    FEMALE("Female")
}

/** Where the maximum heart rate used for zones comes from. */
enum class MaxHeartRateSource(val description: String) {
    ENTERED("your max heart rate"),
    AGE_ESTIMATE("estimated from your age"),
    HIGHEST_RECORDED("the highest heart rate you've recorded")
}

/** Body data the user enters on the Profile tab; every field is optional. */
data class BodyProfile(
    val birthYear: Int? = null,
    val sex: BodySex = BodySex.UNSPECIFIED,
    val heightCm: Double? = null,
    /** Entered body weight; when null the latest Health Connect weight is used instead. */
    val weightKg: Double? = null,
    val restingHeartRateBpm: Int? = null,
    val maxHeartRateBpm: Int? = null
) {
    val isEmpty: Boolean
        get() = this == BodyProfile()

    fun ageIn(year: Int): Int? = birthYear?.let { year - it }?.takeIf { it in 5..BodyMetrics.MAX_AGE }

    /** Tanaka et al. (2001): 208 − 0.7 × age, which fits adults better than 220 − age. */
    fun estimatedMaxHeartRate(year: Int): Int? = ageIn(year)?.let { (208 - 0.7 * it).roundToInt() }
}

object BodyMetrics {
    /** Oldest age [BodyProfile.ageIn] accepts. */
    const val MAX_AGE = 120
    val HEIGHT_CM_RANGE = 100.0..250.0
    val WEIGHT_KG_RANGE = 25.0..350.0
    val RESTING_HR_RANGE = 30..120
    val MAX_HR_RANGE = 100..230

    fun bmi(heightCm: Double?, weightKg: Double?): Double? {
        if (heightCm == null || weightKg == null || heightCm <= 0.0) return null
        val meters = heightCm / 100.0
        return weightKg / (meters * meters)
    }

    /**
     * Energy from heart rate, Keytel et al. (2005), for [minutes] at an average of [averageBpm].
     * Needs age and weight; with sex not set, the male and female equations are averaged.
     * Null when an input is missing or the result is not positive.
     */
    fun heartRateCalories(
        averageBpm: Double,
        minutes: Double,
        ageYears: Int?,
        weightKg: Double?,
        sex: BodySex
    ): Double? {
        if (ageYears == null || weightKg == null || averageBpm <= 0.0 || minutes <= 0.0) return null
        val male = (-55.0969 + 0.6309 * averageBpm + 0.1988 * weightKg + 0.2017 * ageYears) / 4.184
        val female = (-20.4022 + 0.4472 * averageBpm - 0.1263 * weightKg + 0.074 * ageYears) / 4.184
        val perMinute = when (sex) {
            BodySex.MALE -> male
            BodySex.FEMALE -> female
            BodySex.UNSPECIFIED -> (male + female) / 2.0
        }
        return (perMinute * minutes).takeIf { it > 0.0 }
    }
}

/** Stored as one JSON string in the app's settings (so it travels with the settings backup). */
object BodyProfileCodec {
    const val PREFS_KEY = "body_profile"

    fun encode(profile: BodyProfile): String = JSONObject().apply {
        profile.birthYear?.let { put("birthYear", it) }
        if (profile.sex != BodySex.UNSPECIFIED) put("sex", profile.sex.name)
        profile.heightCm?.let { put("heightCm", it) }
        profile.weightKg?.let { put("weightKg", it) }
        profile.restingHeartRateBpm?.let { put("restingHeartRateBpm", it) }
        profile.maxHeartRateBpm?.let { put("maxHeartRateBpm", it) }
    }.toString()

    fun decode(json: String?): BodyProfile {
        if (json.isNullOrBlank()) return BodyProfile()
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return BodyProfile()
        fun double(key: String) = if (root.has(key) && !root.isNull(key)) root.optDouble(key).takeIf { !it.isNaN() } else null
        fun int(key: String) = double(key)?.toInt()
        return BodyProfile(
            birthYear = int("birthYear"),
            sex = BodySex.entries.find { it.name == root.optString("sex") } ?: BodySex.UNSPECIFIED,
            heightCm = double("heightCm"),
            weightKg = double("weightKg"),
            restingHeartRateBpm = int("restingHeartRateBpm"),
            maxHeartRateBpm = int("maxHeartRateBpm")
        )
    }
}
