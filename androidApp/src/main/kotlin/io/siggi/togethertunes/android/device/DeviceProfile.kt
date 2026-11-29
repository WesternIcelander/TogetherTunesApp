package io.siggi.togethertunes.android.device

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import io.siggi.togethertunes.shared.viewmodel.SignInChoices

/** What kind of device the app runs on, for the sign-in screen. */
enum class DeviceKind {
    /** A phone, tablet, laptop or anything else with a usable keyboard: the browser login leads. */
    OTHER,

    /** A standalone VR / XR headset: typing a password is awkward, "Sign in with a code" leads. */
    HEADSET,

    /** A TV (leanback): typing with a remote is awkward, "Sign in with a code" leads. */
    TV,
}

/** What the app knows about the device: `Build.MANUFACTURER`, `Build.MODEL` and the system feature names. */
data class DeviceTraits(val manufacturer: String, val model: String, val features: Set<String>) {
    fun hasFeature(name: String) = name in features
    fun hasFeaturePrefix(prefix: String) = features.any { it.startsWith(prefix) }

    companion object {
        /** This device's traits. */
        fun current(context: Context): DeviceTraits = DeviceTraits(
            manufacturer = Build.MANUFACTURER.orEmpty(),
            model = Build.MODEL.orEmpty(),
            features = context.packageManager.systemAvailableFeatures.mapNotNull { it.name }.toSet(),
        )
    }
}

/**
 * The detected device: its [kind] and the [name] sent as `device_name` with a login, so the session is
 * recognisable in Settings → Sessions ("Meta Quest 3", "Google Pixel 8"). The name never reaches the
 * app's own UI (only the server's session list), so product names are fine here.
 */
data class DeviceProfile(val kind: DeviceKind, val name: String, val rule: String) {
    /** Headsets and TVs lead with "Sign in with a code". */
    val signInChoices: SignInChoices get() = SignInChoices(leadWithCode = kind != DeviceKind.OTHER)

    companion object {
        fun current(context: Context): DeviceProfile = detect(DeviceTraits.current(context))

        /** The first rule of [RULES] that matches [traits], else [DeviceKind.OTHER]. */
        fun detect(traits: DeviceTraits): DeviceProfile {
            for (rule in RULES) {
                if (rule.matches(traits)) return DeviceProfile(rule.kind, rule.name(traits), rule.id)
            }
            return DeviceProfile(DeviceKind.OTHER, plainName(traits), "other") // not-ui
        }

        /**
         * Devices where typing a password is awkward, in the order they are checked. The values were
         * checked against the vendors' documentation on 2026-11-29 (see each rule); where a vendor
         * documents no exact value, the rule says so and is kept loose but specific.
         */
        val RULES: List<DeviceRule> = listOf(
            // Meta Quest (Horizon OS): Build.MANUFACTURER is "Oculus" on every Quest (Quest, 2, Pro, 3, 3S),
            // Build.MODEL the product name ("Quest 3"). Meta's VR system feature
            // android.hardware.vr.headtracking is what every Quest app declares (Meta, "Mobile native
            // manifest"); it is checked by the generic headset rule below.
            DeviceRule(
                id = "meta-quest", // not-ui
                kind = DeviceKind.HEADSET,
                matches = { it.manufacturer.equals("Oculus", ignoreCase = true) || it.manufacturer.equals("Meta", ignoreCase = true) }, // not-ui
                name = { t ->
                    val model = t.model.trim()
                    when {
                        model.startsWith("Meta ", ignoreCase = true) -> model
                        model.startsWith("Quest", ignoreCase = true) -> "Meta $model" // not-ui
                        else -> "Meta Quest" // not-ui
                    }
                },
            ),
            // PICO (Neo 3, 4, 4 Ultra): PICO's SDK FAQ identifies its devices by Build.MANUFACTURER ("Pico");
            // models are product codes (e.g. "A8110"), so the name keeps the brand in front.
            DeviceRule(
                id = "pico", // not-ui
                kind = DeviceKind.HEADSET,
                matches = { it.manufacturer.equals("Pico", ignoreCase = true) }, // not-ui
                name = { t -> brandName("PICO", t.model) }, // not-ui
            ),
            // HTC VIVE Focus / XR Elite / Focus Vision: manufacturer "HTC" and a "VIVE" model. HTC documents
            // no exact Build.MODEL; HTC phones never have "VIVE" in their model.
            DeviceRule(
                id = "htc-vive", // not-ui
                kind = DeviceKind.HEADSET,
                matches = { it.manufacturer.equals("HTC", ignoreCase = true) && it.model.contains("VIVE", ignoreCase = true) }, // not-ui
                name = { t -> brandName("HTC", t.model) }, // not-ui
            ),
            // Android XR (e.g. Samsung's headset): the system features android.software.xr.api.spatial and
            // android.software.xr.api.openxr (androidx.xr ManifestFeature, PackageManager.hasSystemFeature).
            DeviceRule(
                id = "android-xr", // not-ui
                kind = DeviceKind.HEADSET,
                matches = { it.hasFeaturePrefix(FEATURE_XR_PREFIX) },
                name = ::plainName,
            ),
            // Any other standalone headset that declares head tracking (Meta's and PICO's VR feature).
            DeviceRule(
                id = "vr-headtracking", // not-ui
                kind = DeviceKind.HEADSET,
                matches = { it.hasFeature(FEATURE_VR_HEADTRACKING) },
                name = ::plainName,
            ),
            // TVs: PackageManager.FEATURE_LEANBACK (every TV device; Android TV / Google TV).
            DeviceRule(
                id = "tv", // not-ui
                kind = DeviceKind.TV,
                matches = { it.hasFeature(PackageManager.FEATURE_LEANBACK) || it.hasFeature(FEATURE_LEANBACK_ONLY) },
                name = { t -> plainName(t).let { if (Regex("\\bTV\\b", RegexOption.IGNORE_CASE).containsMatchIn(it)) it else "$it TV" } }, // not-ui
            ),
        )

        const val FEATURE_VR_HEADTRACKING = "android.hardware.vr.headtracking" // not-ui
        const val FEATURE_XR_PREFIX = "android.software.xr." // not-ui
        const val FEATURE_LEANBACK_ONLY = "android.software.leanback_only" // not-ui

        /** "Manufacturer Model", without repeating the manufacturer when the model starts with it ("Google Pixel 8"). */
        fun plainName(traits: DeviceTraits): String {
            val manufacturer = traits.manufacturer.trim().replaceFirstChar { it.uppercase() }
            val model = traits.model.trim()
            return when {
                model.isEmpty() -> manufacturer.ifEmpty { "Android device" } // not-ui
                manufacturer.isEmpty() || model.startsWith(manufacturer, ignoreCase = true) -> model
                else -> "$manufacturer $model"
            }
        }

        private fun brandName(brand: String, model: String): String {
            val m = model.trim()
            return when {
                m.isEmpty() -> brand
                m.startsWith(brand, ignoreCase = true) -> brand + m.substring(brand.length)
                else -> "$brand $m"
            }
        }
    }
}

/** One row of [DeviceProfile.RULES]: when it [matches], the device is a [kind] called [name]. */
class DeviceRule(
    val id: String,
    val kind: DeviceKind,
    val matches: (DeviceTraits) -> Boolean,
    val name: (DeviceTraits) -> String,
)
