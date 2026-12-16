import SwiftUI

/// The bottom bar: Plan, Journey, Settings.
struct AppTabBar: View {
    let selected: AppTab
    let onSelect: (AppTab) -> Void
    @Environment(\.colors) private var c

    var body: some View {
        HStack(spacing: 4) {
            ForEach([AppTab.plan, .journey, .settings], id: \.self) { tab in
                let isSelected = tab == selected
                Button { onSelect(tab) } label: {
                    VStack(spacing: 2) {
                        Image(systemName: tab.systemImage).font(.title3).frame(height: 26)
                        Text(tab.title).font(.caption2).lineLimit(1).minimumScaleFactor(0.8)
                    }
                    .foregroundStyle(isSelected ? c.head : c.muted)
                    .frame(maxWidth: .infinity, minHeight: 44)
                    .padding(.vertical, 4)
                    .background(isSelected ? c.surface : Color.clear, in: RoundedRectangle(cornerRadius: 14))
                }
                .buttonStyle(.plain)
                .accessibilityLabel(tab.title)
                .accessibilityAddTraits(isSelected ? .isSelected : [])
            }
        }
        .dynamicTypeSize(...DynamicTypeSize.xxxLarge)   // three fixed slots: cap the growth so labels never wrap
        .padding(.horizontal, 12).padding(.top, 6).padding(.bottom, 4)
        .background(c.bg)
        .overlay(alignment: .top) { Rectangle().fill(c.surface2).frame(height: 1) }
    }
}
