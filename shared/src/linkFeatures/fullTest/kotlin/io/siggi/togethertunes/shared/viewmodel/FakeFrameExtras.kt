package io.siggi.togethertunes.shared.viewmodel

/** A frame's link feature parts for tests: [allowed] decides who may import links; Add from link is recorded. */
class FakeFrameExtras(var allowed: Boolean = true, val calls: MutableList<String> = mutableListOf()) : FrameExtras {
    override val addLink: AddFromLinkViewModel? = null
    override val canImportLinks: Boolean get() = allowed
    override val canAddFromLink: Boolean get() = allowed

    override fun addFromLink(options: AddLinkOptions) {
        calls += "addFromLink $options"
    }
}
