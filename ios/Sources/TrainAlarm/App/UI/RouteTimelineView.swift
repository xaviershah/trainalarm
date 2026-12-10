import SwiftUI

/// The tracking screen's route: a header line and a vertical timeline with an estimated position marker.
/// Words come from `RouteTimelineText`; this only lays them out. No map, no GPS.
struct RouteTimelineView: View {
    let timeline: RouteTimeline
    let display: TrackingDisplay
    let routeChanged: Bool
    @Environment(\.colors) private var c

    private let lineWidth: CGFloat = 2
    private let gutter: CGFloat = 22

    var body: some View {
        let notice = RouteTimelineText.notice(display)
        let marker = notice == nil ? RouteTimelineText.positionLabel(timeline) : nil
        VStack(alignment: .leading, spacing: 10) {
            Text(RouteTimelineText.header(timeline)).font(.headline).foregroundStyle(c.head)
                .accessibilityAddTraits(.isHeader)
            if routeChanged {
                Pill(text: RouteTimelineText.routeChanged, style: .late)
            }
            if let notice { Pill(text: notice, style: display.cancelled ? .bad : .plain) }
            VStack(alignment: .leading, spacing: 0) {
                ForEach(Array(entries(marker: marker).enumerated()), id: \.offset) { _, entry in
                    switch entry {
                    case .item(.row(let row)): rowView(row)
                    case .item(let collapse): collapseView(RouteTimelineText.collapseLabel(collapse))
                    case .marker(let text): markerView(text)
                    }
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityElement(children: .contain)
    }

    private enum Entry { case item(RouteTimeline.Item), marker(String) }

    /// The items with the position marker slotted in: before the row the train is heading to, after the row it is at.
    private func entries(marker: String?) -> [Entry] {
        let items = timeline.items()
        guard let marker else { return items.map(Entry.item) }
        var out: [Entry] = []
        var placed = false
        func place() { if !placed { out.append(.marker(marker)); placed = true } }
        switch timeline.position {
        case .beforeBoarding: place()
        default: break
        }
        for item in items {
            if case .row(let row) = item, case .between(_, let to, _) = timeline.position, row.index >= to.index { place() }
            out.append(.item(item))
            if case .row(let row) = item, case .atStop(let at) = timeline.position, row.index == at.index { place() }
        }
        place()
        return out
    }

    private func rowView(_ row: RouteTimeline.Row) -> some View {
        let shown = RouteTimelineText.display(row, eta: display.eta)
        let onTeal = row.isDestination
        let text: Color = onTeal ? c.onTeal : (row.state == .next || row.state == .atStop ? c.head : c.text)
        return HStack(spacing: 10) {
            dot(row).frame(width: gutter)
            Text(row.stop.station.name)
                .font(row.state == .next || row.state == .atStop || onTeal ? .headline : .subheadline)
                .strikethrough(row.isCancelled)
            Spacer(minLength: 6)
            if let delay = shown.delayMinutes, delay != 0, row.state != .passed, !row.isCancelled {
                Pill(text: delay > 0 ? "\(delay) min late" : "\(-delay) min early", style: delay > 0 ? .late : .plain)
            }
            if let time = shown.time {
                DotTime(hm: TimeText.clock(time), size: 20, color: text).opacity(row.isCancelled ? 0.6 : 1)
            }
        }
        .foregroundStyle(text)
        .padding(.vertical, 9).padding(.trailing, 12)
        .background(alignment: .leading) { line.padding(.leading, gutter / 2 - lineWidth / 2) }
        .background { if onTeal { RoundedRectangle(cornerRadius: 14).fill(c.teal).padding(.leading, gutter + 2) } }
        .opacity(row.state == .passed ? 0.5 : 1)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(RouteTimelineText.rowLabel(row, eta: display.eta))
    }

    private func dot(_ row: RouteTimeline.Row) -> some View {
        let highlighted = row.state == .next || row.state == .atStop
        let size: CGFloat = highlighted ? 16 : 10
        return Circle()
            .fill(highlighted ? c.accent : (row.isDestination ? c.teal : (row.state == .passed ? c.muted : c.surface)))
            .overlay { Circle().stroke(row.state == .passed ? c.muted : c.teal, lineWidth: highlighted ? 0 : 2) }
            .frame(width: size, height: size)
    }

    private var line: some View { Rectangle().fill(c.muted.opacity(0.6)).frame(width: lineWidth) }

    private func collapseView(_ label: String) -> some View {
        HStack(spacing: 10) {
            Color.clear.frame(width: gutter)
            Text(label).font(.footnote).foregroundStyle(c.muted)
            Spacer()
        }
        .padding(.vertical, 6)
        .background(alignment: .leading) { line.padding(.leading, gutter / 2 - lineWidth / 2) }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(label)
    }

    private func markerView(_ label: String) -> some View {
        HStack(spacing: 10) {
            Image(systemName: "tram.fill").font(.caption).foregroundStyle(c.onAccent)
                .frame(width: gutter, height: gutter).background(c.accent, in: Circle())
            Text(label).font(.footnote.italic()).foregroundStyle(c.tealText)
            Spacer()
        }
        .padding(.vertical, 4)
        .background(alignment: .leading) { line.padding(.leading, gutter / 2 - lineWidth / 2) }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(label)
    }
}
