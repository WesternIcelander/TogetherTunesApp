import Shared
import SwiftUI

// Find a music video's sheet on the item page, full builds only (PLAN.md A12): the AppStore configuration leaves
// this file out (project.yml).
/// Find a music video's sheet: the song, "Searching…", then a row per candidate with its still, title, uploader ·
/// length · type, Open in browser and Use this video; the server's errors; Cancel.
struct VideoSearchSheet: View {
    @ObservedObject var page: ItemPageModel
    @Environment(\.openURL) private var openURL

    var body: some View {
        if let d = page.tools.extras.videoSearch {
            DialogContainer(
                title: VideoSearchKt.FIND_VIDEO_TITLE,
                okLabel: nil,
                okEnabled: false,
                okId: "item.videoSearch.ok",
                cancelId: "item.videoSearch.cancel",
                onOK: {},
                onCancel: { page.tool { $0.closeVideoSearch() } }
            ) {
                Form {
                    Section {
                        if let status = d.status {
                            HStack(spacing: 8) {
                                if d.candidates.isEmpty && d.error == nil && status == TT.SEARCHING { ProgressView() }
                                Text(status)
                            }
                            .accessibilityElement(children: .combine)
                            .accessibilityIdentifier("item.videoSearch.status")
                        }
                        ForEach(d.candidates, id: \.videoId) { c in candidate(c, d) }
                    } header: {
                        Text(d.songTitle).textCase(nil).accessibilityIdentifier("item.videoSearch.song")
                    }
                    if let error = d.error {
                        Section {
                            Text(error).foregroundColor(.red).accessibilityIdentifier("item.videoSearch.error")
                        }
                    }
                }
            }
        }
    }

    private func candidate(_ c: VideoCandidateRow, _ d: VideoSearchState) -> some View {
        HStack(alignment: .top, spacing: 12) {
            // A still from another host: loaded without the account's headers.
            AsyncImage(url: URL(string: c.thumbnailUrl)) { image in
                image.resizable().scaledToFill()
            } placeholder: {
                Color.secondary.opacity(0.18)
            }
            .frame(width: 128, height: 72)
            .clipShape(RoundedRectangle(cornerRadius: 4))
            .accessibilityHidden(true)
            .accessibilityIdentifier("item.videoSearch.thumb." + c.videoId)
            VStack(alignment: .leading, spacing: 4) {
                Text(c.title).fontWeight(.semibold)
                if !c.detail.isEmpty { Text(c.detail).font(.callout).foregroundColor(.secondary) }
                HStack(spacing: 8) {
                    Button(VideoSearchRulesKt.VIDEO_PREVIEW_LABEL) {
                        if let url = URL(string: c.watchUrl) { openURL(url) }
                    }
                    .accessibilityIdentifier("item.videoSearch.open." + c.videoId)
                    Button(VideoSearchRulesKt.VIDEO_USE_LABEL) { page.tool { $0.pickVideo(videoId: c.videoId) } }
                        .disabled(d.picking)
                        .accessibilityIdentifier("item.videoSearch.use." + c.videoId)
                }
                .buttonStyle(.bordered)
            }
        }
        .padding(.vertical, 4)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("item.videoSearch.row." + c.videoId)
    }
}
