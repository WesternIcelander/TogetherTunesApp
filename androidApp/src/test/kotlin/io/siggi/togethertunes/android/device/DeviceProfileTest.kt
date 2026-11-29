package io.siggi.togethertunes.android.device

import io.siggi.togethertunes.shared.viewmodel.SignInMethod
import kotlin.test.Test
import kotlin.test.assertEquals

class DeviceProfileTest {
    private val phoneFeatures = setOf("android.hardware.touchscreen", "android.hardware.telephony", "android.hardware.camera")

    private fun detect(manufacturer: String, model: String, vararg features: String) =
        DeviceProfile.detect(DeviceTraits(manufacturer, model, features.toSet()))

    private fun check(p: DeviceProfile, kind: DeviceKind, name: String, rule: String) {
        assertEquals(kind, p.kind, p.toString())
        assertEquals(name, p.name, p.toString())
        assertEquals(rule, p.rule, p.toString())
    }

    @Test
    fun metaQuest() {
        check(detect("Oculus", "Quest 3", DeviceProfile.FEATURE_VR_HEADTRACKING), DeviceKind.HEADSET, "Meta Quest 3", "meta-quest")
        check(detect("Oculus", "Quest 3S"), DeviceKind.HEADSET, "Meta Quest 3S", "meta-quest")
        check(detect("Oculus", "Quest Pro"), DeviceKind.HEADSET, "Meta Quest Pro", "meta-quest")
        check(detect("Oculus", "Quest"), DeviceKind.HEADSET, "Meta Quest", "meta-quest")
        check(detect("oculus", "Hollywood"), DeviceKind.HEADSET, "Meta Quest", "meta-quest")
        check(detect("Meta", "Meta Quest 4"), DeviceKind.HEADSET, "Meta Quest 4", "meta-quest")
    }

    @Test
    fun otherHeadsets() {
        check(detect("Pico", "A8110"), DeviceKind.HEADSET, "PICO A8110", "pico")
        check(detect("PICO", "Pico Neo 3"), DeviceKind.HEADSET, "PICO Neo 3", "pico")
        check(detect("HTC", "VIVE Focus 3"), DeviceKind.HEADSET, "HTC VIVE Focus 3", "htc-vive")
        check(detect("HTC", "HTC VIVE XR Series"), DeviceKind.HEADSET, "HTC VIVE XR Series", "htc-vive")
        check(detect("samsung", "SM-I610", "android.software.xr.api.spatial"), DeviceKind.HEADSET, "Samsung SM-I610", "android-xr")
        check(detect("Google", "XR dev kit", "android.software.xr.api.openxr"), DeviceKind.HEADSET, "Google XR dev kit", "android-xr")
        check(detect("Acme", "VR1", DeviceProfile.FEATURE_VR_HEADTRACKING), DeviceKind.HEADSET, "Acme VR1", "vr-headtracking")
    }

    @Test
    fun tvs() {
        check(detect("Google", "Chromecast", "android.software.leanback"), DeviceKind.TV, "Google Chromecast TV", "tv")
        check(detect("NVIDIA", "SHIELD Android TV", "android.software.leanback"), DeviceKind.TV, "NVIDIA SHIELD Android TV", "tv")
        check(detect("Sony", "BRAVIA 4K", "android.software.leanback_only"), DeviceKind.TV, "Sony BRAVIA 4K TV", "tv")
    }

    @Test
    fun phonesTabletsAndOthers() {
        check(detect("Google", "Pixel 8", *phoneFeatures.toTypedArray()), DeviceKind.OTHER, "Google Pixel 8", "other")
        check(detect("samsung", "SM-S921B"), DeviceKind.OTHER, "Samsung SM-S921B", "other")
        check(detect("OnePlus", "OnePlus 12"), DeviceKind.OTHER, "OnePlus 12", "other")
        // An HTC phone isn't a headset.
        check(detect("HTC", "HTC U12+"), DeviceKind.OTHER, "HTC U12+", "other")
        check(detect("Google", "sdk_gphone64_arm64"), DeviceKind.OTHER, "Google sdk_gphone64_arm64", "other")
        check(detect("", ""), DeviceKind.OTHER, "Android device", "other")
    }

    @Test
    fun signInLeadsWithTheCodeOnHeadsetsAndTvs() {
        assertEquals(SignInMethod.CODE, detect("Oculus", "Quest 3").signInChoices.primary)
        assertEquals(SignInMethod.CODE, detect("Google", "Chromecast", "android.software.leanback").signInChoices.primary)
        assertEquals(SignInMethod.BROWSER, detect("Google", "Pixel 8").signInChoices.primary)
        assertEquals(SignInMethod.CODE, detect("Google", "Pixel 8").signInChoices.secondary)
    }

    @Test
    fun namesFitTheServersLimit() {
        for (rule in DeviceProfile.RULES) {
            val name = rule.name(DeviceTraits("Oculus", "Quest 3", emptySet()))
            assert(name.length <= 64)
        }
        assertEquals(6, DeviceProfile.RULES.map { it.id }.toSet().size)
    }
}
