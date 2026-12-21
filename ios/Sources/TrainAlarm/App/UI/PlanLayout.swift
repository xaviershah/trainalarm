import SwiftUI

extension View {
    /// At least 44 x 44 points to tap, with the whole frame tappable (small text buttons otherwise miss).
    func tapTarget(alignment: Alignment = .leading) -> some View {
        frame(minWidth: 44, minHeight: 44, alignment: alignment).contentShape(Rectangle())
    }
}
