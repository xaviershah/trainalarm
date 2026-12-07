import Foundation

/// Where field-test lines go.
protocol FieldLogSink: Sendable {
    func log(_ line: String)
}

/// Append-through, rotating text log for the field test (spec §4.5). Debug builds only: release builds never create one.
final class FieldLog: FieldLogSink, @unchecked Sendable {
    let fileURL: URL
    private let maxLines: Int
    private let now: () -> Date
    private let lock = NSLock()
    private var lines: [String]

    init(fileURL: URL, maxLines: Int = 500, now: @escaping () -> Date = { Date() }) {
        self.fileURL = fileURL
        self.maxLines = maxLines
        self.now = now
        let existing = (try? String(contentsOf: fileURL, encoding: .utf8)) ?? ""
        lines = Array(existing.split(separator: "\n").map(String.init).suffix(maxLines))
    }

    /// The one log the app writes and the developer harness shares and clears.
    static let shared = FieldLog.makeDefault()

    /// `Documents/field-log.txt`, so the Files app and the share sheet can reach it. The file exists from the start.
    static func makeDefault() -> FieldLog {
        let documents = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
        let url = documents.appendingPathComponent("field-log.txt")
        if !FileManager.default.fileExists(atPath: url.path) { FileManager.default.createFile(atPath: url.path, contents: nil) }
        return FieldLog(fileURL: url)
    }

    func log(_ line: String) {
        lock.lock(); defer { lock.unlock() }
        let stamped = "\(FieldLogFormat.iso(now())) \(FieldLogFormat.sanitize(line))"
        lines.append(stamped)
        if lines.count > maxLines {
            lines.removeFirst(lines.count - maxLines)
            try? (lines.joined(separator: "\n") + "\n").write(to: fileURL, atomically: true, encoding: .utf8)
        } else {
            append(stamped + "\n")
        }
    }

    func contents() -> String {
        lock.lock(); defer { lock.unlock() }
        return lines.joined(separator: "\n")
    }

    func clear() {
        lock.lock(); defer { lock.unlock() }
        lines.removeAll()
        try? "".write(to: fileURL, atomically: true, encoding: .utf8)
    }

    private func append(_ text: String) {
        if !FileManager.default.fileExists(atPath: fileURL.path) { FileManager.default.createFile(atPath: fileURL.path, contents: nil) }
        guard let handle = try? FileHandle(forWritingTo: fileURL) else { return }
        defer { try? handle.close() }
        _ = try? handle.seekToEnd()
        try? handle.write(contentsOf: Data(text.utf8))
    }
}
