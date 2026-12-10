import Shared
import SwiftUI

enum Route: Hashable {
    case album(String)
    case artist(String)
    case playlist(String)

    init?(_ item: Item) {
        if item.kind == ItemKind.album {
            self = .album(item.id)
        } else if item.kind == ItemKind.artist {
            self = .artist(item.id)
        } else if item.kind == ItemKind.playlist {
            self = .playlist(item.id)
        } else {
            return nil
        }
    }
}

extension View {
    func browseDestinations() -> some View {
        navigationDestination(for: Route.self) { route in
            DetailView(route: route)
        }
    }
}

struct Artwork: View {
    let url: String?
    let size: CGFloat
    var circular = false

    var body: some View {
        AsyncImage(url: url.flatMap { URL(string: $0) }) { image in
            image.resizable().aspectRatio(contentMode: .fill)
        } placeholder: {
            Rectangle().fill(.quaternary)
        }
        .frame(width: size, height: size)
        .clipShape(circular ? AnyShape(Circle()) : AnyShape(RoundedRectangle(cornerRadius: size / 12)))
    }
}

/// Navigates for albums, artists and playlists; plays songs.
struct ItemLink<Label: View>: View {
    let item: Item
    let siblings: [Item]
    @ViewBuilder let label: () -> Label

    var body: some View {
        if let route = Route(item) {
            NavigationLink(value: route, label: label).buttonStyle(.plain)
        } else if item.kind == ItemKind.song {
            Button {
                item.play(among: siblings)
            } label: {
                label()
            }
            .buttonStyle(.plain)
        } else {
            label()
        }
    }
}

struct ItemCard: View {
    let item: Item

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            Artwork(url: item.thumbnail, size: 150, circular: item.kind == ItemKind.artist)
            Text(item.title).font(.subheadline.weight(.medium)).lineLimit(2)
            if let subtitle = item.subtitle {
                Text(subtitle).font(.caption).foregroundStyle(.secondary).lineLimit(1)
            }
        }
        .frame(width: 150, alignment: .leading)
    }
}

struct ItemRow: View {
    let item: Item

    var body: some View {
        HStack(spacing: 12) {
            Artwork(url: item.thumbnail, size: 48, circular: item.kind == ItemKind.artist)
            VStack(alignment: .leading, spacing: 2) {
                Text(item.title).lineLimit(1)
                HStack(spacing: 4) {
                    if item.isExplicit {
                        Image(systemName: "e.square.fill").font(.caption)
                    }
                    if let subtitle = item.subtitle {
                        Text(subtitle).font(.subheadline).lineLimit(1)
                    }
                }
                .foregroundStyle(.secondary)
            }
            Spacer(minLength: 0)
        }
        .contentShape(.rect)
    }
}

struct ShelfView: View {
    let shelf: Shelf

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text(shelf.title).font(.title2.bold()).padding(.horizontal)
            ScrollView(.horizontal) {
                LazyHStack(alignment: .top, spacing: 12) {
                    ForEach(Array(shelf.items.enumerated()), id: \.offset) { _, item in
                        ItemLink(item: item, siblings: shelf.items) {
                            ItemCard(item: item)
                        }
                    }
                }
                .padding(.horizontal)
            }
            .scrollIndicators(.hidden)
        }
    }
}

struct ShelfList: View {
    let shelves: [Shelf]

    var body: some View {
        LazyVStack(alignment: .leading, spacing: 28) {
            ForEach(Array(shelves.enumerated()), id: \.offset) { _, shelf in
                ShelfView(shelf: shelf)
            }
        }
    }
}
