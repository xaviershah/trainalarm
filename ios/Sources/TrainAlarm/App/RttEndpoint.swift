import Foundation

/// Where RTT data comes from, decided once at launch. Pure: no Bundle, no launch arguments, no compile flags are read
/// here, so every row of the table in docs/release-prep.md, How the app picks its data source is a unit test.
/// Android ports the same names and table (RttEndpoint.kt).
enum RttEndpoint: Equatable {
    /// The developer's own refresh token, straight to data.rtt.io (debug builds only).
    case direct(token: String)
    /// A proxy that holds the RTT token; the app sends no Authorization header.
    case proxy(baseURL: URL)
    case unavailable

    /// - Release (`isDebug` false): only a valid https `proxyBaseURL` gives `.proxy`; the token and the override are never read.
    /// - Debug: a valid override wins; else a token gives `.direct`; else a valid build-config URL gives `.proxy`.
    static func resolve(token: String?, proxyBaseURL: String?, isDebug: Bool, debugOverride: String?) -> RttEndpoint {
        guard isDebug else {
            return validatedBaseURL(proxyBaseURL, isDebug: false).map { .proxy(baseURL: $0) } ?? .unavailable
        }
        if let url = validatedBaseURL(debugOverride, isDebug: true) { return .proxy(baseURL: url) }
        if let token = RttToken.parse(token) { return .direct(token: token) }
        if let url = validatedBaseURL(proxyBaseURL, isDebug: true) { return .proxy(baseURL: url) }
        return .unavailable
    }

    /// The picker's "live data is not set up" notice shows only for `.unavailable`.
    var liveDataSetUp: Bool { self != .unavailable }

    /// Debug builds enter the demo for a scenario, `-demo`, or when no live data source resolved. A debug build with
    /// only a proxy URL has an endpoint, so it uses the proxy and not the demo.
    func entersDemo(hasScenario: Bool, demoArgument: Bool) -> Bool {
        hasScenario || demoArgument || self == .unavailable
    }

    /// The value after `-trainalarm-proxy-url` (debug builds only read it; validation happens in `resolve`).
    static func debugOverride(arguments: [String]) -> String? {
        guard let i = arguments.firstIndex(of: "-trainalarm-proxy-url"), i + 1 < arguments.count else { return nil }
        return arguments[i + 1]
    }

    private static let loopbackHosts: Set<String> = ["localhost", "127.0.0.1", "::1", "[::1]"]

    /// The normalised base URL, or nil if `raw` is not acceptable. https always; http only in debug and only for the
    /// exact hosts localhost, 127.0.0.1 and [::1] (the host is read from URLComponents, never matched as a string
    /// prefix, so `127.0.0.1.evil.com` and `http://localhost@evil.com` fail). No userinfo, query or fragment (even
    /// an empty `?` or `#`); trailing slashes are stripped; scheme and host are lowercased (path case is kept).
    static let proxyPlaceholder = "$(RTT_PROXY_BASE_URL)"

    static func validatedBaseURL(_ raw: String?, isDebug: Bool, placeholder: String = RttEndpoint.proxyPlaceholder) -> URL? {
        guard let text = raw?.trimmingCharacters(in: .whitespacesAndNewlines), !text.isEmpty,
              text != placeholder,
              var components = URLComponents(string: text),
              let scheme = components.scheme?.lowercased(),
              let host = components.host?.lowercased(), !host.isEmpty,
              components.user == nil, components.password == nil,
              components.query == nil, components.fragment == nil else { return nil }
        switch scheme {
        case "https": break
        case "http": guard isDebug, loopbackHosts.contains(host) else { return nil }
        default: return nil
        }
        components.scheme = scheme
        components.host = host
        while components.path.hasSuffix("/") { components.path.removeLast() }
        return components.url
    }

    /// Reads the Info.plist value: nil for nothing, whitespace, or the unexpanded build-setting placeholder.
    static func parseBuildValue(_ raw: Any?, placeholder: String = RttEndpoint.proxyPlaceholder) -> String? {
        guard let text = (raw as? String)?.trimmingCharacters(in: .whitespacesAndNewlines),
              !text.isEmpty, text != placeholder else { return nil }
        return text
    }

    static var buildProxyBaseURL: String? { parseBuildValue(Bundle.main.object(forInfoDictionaryKey: "RTTProxyBaseURL")) }
}
