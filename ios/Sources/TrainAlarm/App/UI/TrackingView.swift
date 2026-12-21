import SwiftUI

struct TrackingView: View {
    @Bindable var model: SessionModel
    @Environment(\.colors) private var c
    @Environment(\.colorScheme) private var scheme
    @Environment(\.verticalSizeClass) private var verticalSizeClass
    /// Set when the map's style never loaded; the map area then stays hidden and this is today's screen.
    @State private var mapFailed = false
    /// The last route that could be drawn, kept (not observed) so a one-tick gap does not rebuild the map view.
    @State private var mapMemory = MapMemory()

    final class MapMemory { var route: RouteMap?; var at: Date? }

    var body: some View {
        GeometryReader { geometry in
            TimelineView(.periodic(from: .now, by: 1)) { context in
                content(now: context.date, height: geometry.size.height)
            }
        }
        .background(c.bg.ignoresSafeArea())
    }

    private func content(now: Date, height: CGFloat) -> some View {
        let display = model.display
        return VStack(spacing: 0) {
            if let map = shownMap(now, display), !mapFailed, verticalSizeClass != .compact {
                RouteMapView(map: map, isDark: scheme == .dark, onFailure: { mapFailed = true })
                    .frame(height: min(260, max(170, height * 0.28)))
            }
            details(display, now)
        }
    }

    private func shownMap(_ now: Date, _ display: TrackingDisplay) -> RouteMap? {
        let current = routeMap(now, display)
        let shown = MapGrace.shown(current: current, lastGood: mapMemory.route, lastGoodAt: mapMemory.at, now: now)
        if let current, current.bounds != nil { mapMemory.route = current; mapMemory.at = now }
        return shown
    }

    private func routeMap(_ now: Date, _ display: TrackingDisplay) -> RouteMap? {
        guard let from = model.from, let to = model.to else { return nil }
        return RouteMapModel.make(stops: model.liveStops, from: from.id, to: to.id, now: now, display: display)
    }

    private func details(_ display: TrackingDisplay, _ now: Date) -> some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                hero(display, now)
                alarmCard(display)
                ForEach(TrackingCards.make(display: display, destination: model.to?.name ?? "Your stop"), id: \.title) { StateCardView(card: $0) }
                if let timeline = routeTimeline(now) {
                    RouteTimelineView(timeline: timeline, display: display, routeChanged: model.routeChanged)
                }
                Text(TrackingCards.footer(locationOff: display.locationOff)).font(.footnote).foregroundStyle(c.muted)
            }
            .padding(18)
        }
        .safeAreaInset(edge: .bottom) {
            BigButton(title: "I'm off") { Task { await model.imOff() } }.padding(18).background(c.bg)
        }
    }

    private func routeTimeline(_ now: Date) -> RouteTimeline? {
        guard let from = model.from, let to = model.to else { return nil }
        return RouteTimeline.make(stops: model.liveStops, from: from.id, to: to.id, now: now)
    }

    private func hero(_ d: TrackingDisplay, _ now: Date) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(model.to?.name ?? "").font(.anton(26)).textCase(.uppercase).foregroundStyle(c.onTeal)
            if let eta = d.eta {
                DotTime(hm: TimeText.countdown(eta.timeIntervalSince(now)), size: 84, color: c.onTeal)
                HStack(spacing: 10) {
                    Text("to go. Arrives").font(.footnote).foregroundStyle(c.onTeal)
                    DotTime(hm: TimeText.clock(eta), size: 22, color: c.onTeal)
                    // The onTeal pill would vanish on the teal card, so "early" uses the plain (surface) pill.
                    if let delay = d.delayMinutes, delay > 0 { Pill(text: "\(delay) min late", style: .late) }
                    else if let delay = d.delayMinutes, delay < 0 { Pill(text: "\(-delay) min early", style: .plain) }
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(18)
        .background(c.teal, in: RoundedRectangle(cornerRadius: 28))
    }

    private func alarmCard(_ d: TrackingDisplay) -> some View {
        HStack {
            VStack(alignment: .leading, spacing: 2) {
                Text("Alarm").font(.caption).foregroundStyle(c.muted)
                if let alarm = d.alarmAt { DotTime(hm: TimeText.clock(alarm), size: 34, color: c.head) }
                if let lead = model.confirm?.leadMinutes {
                    Text(leadValueLine(lead)).font(.footnote).foregroundStyle(c.muted)
                }
            }
            Spacer()
            if d.alarmNotSet { Pill(text: "NOT SET", style: .bad) }
            else { Text("Set").font(.subheadline.bold()).foregroundStyle(c.tealText) }
        }
        .padding(.horizontal, 14).padding(.vertical, 12)
        .background(c.surface, in: RoundedRectangle(cornerRadius: 16))
        .accessibilityElement(children: .combine)
    }
}

struct StateCardView: View {
    let card: StateCard
    @Environment(\.colors) private var c

    var body: some View {
        VStack(alignment: .leading, spacing: 3) {
            Text(card.title).font(prominent ? .anton(24) : .headline).textCase(prominent ? .uppercase : nil).foregroundStyle(titleColor)
            Text(card.detail).font(.footnote).foregroundStyle(detailColor)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.horizontal, 16).padding(.vertical, 14)
        .background(background, in: RoundedRectangle(cornerRadius: 18))
        .overlay { if card.tone == .error { RoundedRectangle(cornerRadius: 18).stroke(c.bad, lineWidth: 1.5) } }
        .accessibilityElement(children: .combine)
    }

    private var prominent: Bool { card.tone == .warn || card.tone == .info }
    private var titleColor: Color {
        switch card.tone { case .warn: return c.onAccent; case .info: return c.onTeal; case .error, .plain: return c.head }
    }
    private var detailColor: Color {
        switch card.tone { case .warn: return c.onAccent; case .info: return c.onTeal; case .error, .plain: return c.text }
    }
    private var background: Color {
        switch card.tone { case .warn: return c.accent; case .info: return c.teal; case .error, .plain: return c.surface }
    }
}

struct EndedView: View {
    let model: SessionModel
    let reason: EndReason
    @Environment(\.colors) private var c

    var body: some View {
        VStack(spacing: 16) {
            Spacer()
            StateCardView(card: card)
            if reason == .arrived, let offer = model.nextOffer { NextTrainCard(model: model, offer: offer) }
            Spacer()
            BigButton(title: "Back to start") { model.returnHome() }
        }
        .padding(18)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(c.bg.ignoresSafeArea())
    }

    private var card: StateCard {
        switch reason {
        case .arrived:
            return StateCard(tone: .info, title: "Arrived", detail: "\(model.to?.name ?? "Your stop"). Tracking has stopped and the alarm is cleared.")
        case .imOff:
            return StateCard(tone: .plain, title: "Tracking stopped", detail: "Your alarm is cleared. Safe travels.")
        }
    }
}
