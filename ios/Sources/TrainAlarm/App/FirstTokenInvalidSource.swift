#if DEBUG
import Foundation

/// Debug launch argument `-trainalarm-expire-access-token` (spec §4.5): the first data call goes out with an invalid
/// access token, so the field test can watch the 401 recovery (one exchange, one retry) against the real service.
actor FirstTokenInvalidSource: AccessTokenSource {
    static let invalidToken = "invalid-debug-token"
    private let base: AccessTokenSource
    private var spent = false

    init(base: AccessTokenSource) { self.base = base }

    func token() async throws -> String {
        if !spent { spent = true; return Self.invalidToken }
        return try await base.token()
    }

    func invalidate(_ rejected: String) async -> Bool {
        _ = await base.invalidate(rejected)
        return true   // the next token() goes to the real source, so a retry is worthwhile
    }
}
#endif
