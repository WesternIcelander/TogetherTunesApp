package io.siggi.togethertunes.ui

import io.siggi.togethertunes.shared.StoreBuild

/** Runs [block] as a store build ([StoreBuild] on, PLAN.md A12), then puts the flag back. */
inline fun <T> asStoreBuild(block: () -> T): T {
    val was = StoreBuild.enabled
    StoreBuild.enabled = true
    try {
        return block()
    } finally {
        StoreBuild.enabled = was
    }
}
