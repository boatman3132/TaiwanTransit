import SwiftUI

/// 日本、韓國、中國車站的卡片：站名（繁中、當地文字、英文）、經過的路線，以及各線的前後站（點了就移過去）
struct WorldStationCard: View {
    let station: WorldRailNetwork.Station
    let stops: [WorldRailNetwork.Stop]
    let onSelect: (WorldRailNetwork.Station) -> Void
    let onClose: () -> Void

    @State private var contentHeight: CGFloat = 0

    private var otherNames: String {
        [station.localName, station.englishName].compactMap { $0 }.joined(separator: "・")
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(alignment: .top) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(station.name).font(.title3.bold())
                    if !otherNames.isEmpty {
                        Text(otherNames).font(.subheadline).foregroundStyle(.secondary)
                    }
                }
                Spacer()
                Button(action: onClose) {
                    Image(systemName: "xmark.circle.fill").font(.title2).foregroundStyle(.secondary)
                }
                .buttonStyle(.plain)
                .accessibilityLabel("關閉")
            }
            // 經過很多條線的大站（例如上海虹橋）：超過高度就可以捲動
            ScrollView {
                VStack(alignment: .leading, spacing: 12) {
                    ForEach(stops) { row($0) }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .background(GeometryReader { geo in
                    Color.clear
                        .onAppear { contentHeight = geo.size.height }
                        .onChange(of: geo.size.height) { _, h in contentHeight = h }
                })
            }
            .scrollBounceBehavior(.basedOnSize)
            .frame(height: min(contentHeight, 230))
        }
        .padding(16)
        .background(RoundedRectangle(cornerRadius: 18).fill(Color(uiColor: .systemBackground))
            .shadow(color: .black.opacity(0.18), radius: 12, y: 2))
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("world.stationCard")
    }

    private func row(_ stop: WorldRailNetwork.Stop) -> some View {
        HStack(alignment: .top, spacing: 10) {
            Capsule().fill(Color(hex: stop.line.color)).frame(width: 5)
            VStack(alignment: .leading, spacing: 4) {
                Text(stop.line.name).font(.subheadline.weight(.semibold))
                if let name = stop.line.operatorName {
                    Text(name).font(.caption).foregroundStyle(.secondary).lineLimit(1)
                }
                // 前後站放得下就排同一列；分岔站或長站名放不下時分兩列
                ViewThatFits(in: .horizontal) {
                    HStack(spacing: 18) { bothNeighbors(stop) }
                    VStack(alignment: .leading, spacing: 4) { bothNeighbors(stop) }
                }
            }
        }
        .fixedSize(horizontal: false, vertical: true)
    }

    @ViewBuilder
    private func bothNeighbors(_ stop: WorldRailNetwork.Stop) -> some View {
        neighbors("往前一站", stop.previous, systemName: "arrow.left")
        neighbors("往後一站", stop.next, systemName: "arrow.right")
    }

    @ViewBuilder
    private func neighbors(_ label: String, _ list: [WorldRailNetwork.Station], systemName: String) -> some View {
        if !list.isEmpty {
            HStack(spacing: 8) {
                Image(systemName: systemName).font(.caption).foregroundStyle(.secondary).accessibilityHidden(true)
                ForEach(list) { st in
                    Button(st.name) { onSelect(st) }
                        .font(.subheadline)
                        .lineLimit(1)
                        .accessibilityLabel("\(label) \(st.name)")
                }
            }
        }
    }
}
