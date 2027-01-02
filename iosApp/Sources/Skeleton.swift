import SwiftUI

/// Grey stand-ins while a screen loads: hidden for the first 0.3 s, so a quick load shows nothing,
/// then shimmering slowly. Under Reduce Motion they stay still.
struct SkeletonStyle: ViewModifier {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion: Bool
    @State private var shown: Bool = false
    @State private var phase: CGFloat = -1

    func body(content: Content) -> some View {
        content
            .mask {
                GeometryReader { (proxy: GeometryProxy) in
                    LinearGradient(
                        colors: reduceMotion ? [Color.black] : [Color.black.opacity(0.55), Color.black, Color.black.opacity(0.55)],
                        startPoint: .leading,
                        endPoint: .trailing
                    )
                    .frame(width: proxy.size.width * 3)
                    .offset(x: proxy.size.width * (phase - 1))
                }
            }
            .opacity(shown ? 1 : 0)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(Text("loading"))
            .task {
                try? await Task.sleep(for: .milliseconds(300))
                shown = true
                guard !reduceMotion else { return }
                withAnimation(.linear(duration: 1.8).repeatForever(autoreverses: false)) {
                    phase = 1
                }
            }
    }
}

extension View {
    func skeleton() -> some View {
        modifier(SkeletonStyle())
    }
}

/// List rows: artwork and two lines of text.
struct SkeletonRows: View {
    var count: Int = 10
    var artwork: CGFloat = Theme.Size.rowArtwork

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            ForEach(0..<count, id: \.self) { (index: Int) in
                HStack(spacing: Theme.Spacing.rowTextGap) {
                    RoundedRectangle(cornerRadius: Theme.Radius.rowArtwork, style: .continuous)
                        .fill(.quaternary)
                        .frame(width: artwork, height: artwork)
                    VStack(alignment: .leading, spacing: 6) {
                        SkeletonLine(width: index % 3 == 0 ? 190 : 150, height: 13)
                        SkeletonLine(width: index % 2 == 0 ? 100 : 120, height: 11)
                    }
                    Spacer(minLength: 0)
                }
                .frame(height: max(Theme.Size.rowHeight, artwork + 8))
            }
        }
        .padding(.horizontal, Theme.Spacing.listMargin)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
        .skeleton()
    }
}

struct SkeletonLine: View {
    let width: CGFloat
    var height: CGFloat = 13

    var body: some View {
        RoundedRectangle(cornerRadius: height / 3, style: .continuous)
            .fill(.quaternary)
            .frame(width: width, height: height)
    }
}
