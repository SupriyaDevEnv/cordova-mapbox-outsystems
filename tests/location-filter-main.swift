import Foundation

// Runs src/ios/LocationJitterFilter.swift against tests/fixtures/location-scenarios.txt,
// the same file LocationJitterFilterTest.java runs, so both platforms must decide alike.
//
//   swiftc src/ios/LocationJitterFilter.swift tests/location-filter-main.swift -o location-filter-tests
//   ./location-filter-tests [fixture]

@main
struct LocationFilterTests {
    static let originLat = 17.68
    static let originLon = 83.25
    static let metersPerDegree = 111_320.0
    static let clockBaseMs: Int64 = 1_000_000_000

    static var failures = 0

    static func ms(_ seconds: String) -> Int64 {
        clockBaseMs + Int64((Double(seconds)! * 1000).rounded())
    }

    static func num(_ token: String) -> Double {
        token == "-" || token == "nan" ? .nan : Double(token)!
    }

    static func fail(_ scenario: String, _ line: Int, _ message: String) {
        failures += 1
        FileHandle.standardError.write("FAIL \(scenario) (line \(line)): \(message)\n".data(using: .utf8)!)
    }

    static func main() {
        let path = CommandLine.arguments.count > 1 ? CommandLine.arguments[1] : "tests/fixtures/location-scenarios.txt"
        guard let text = try? String(contentsOfFile: path, encoding: .utf8) else {
            fatalError("Cannot read \(path)")
        }

        var filter: LocationJitterFilter?
        var scenario = ""
        var records = 0
        var segments = 0
        var scenarios = 0
        var fixes = 0

        let lines = text.replacingOccurrences(of: "\r\n", with: "\n").components(separatedBy: "\n")
        for (index, raw) in lines.enumerated() {
            let line = raw.trimmingCharacters(in: .whitespaces)
            let lineNumber = index + 1
            if line.isEmpty || line.hasPrefix("#") { continue }
            let parts = line.split(whereSeparator: { $0 == " " || $0 == "\t" }).map(String.init)

            switch parts[0] {
            case "scenario":
                scenario = parts[1]
                let next = LocationJitterFilter()
                next.setProfile(LocationJitterFilter.profile(named: parts[2]))
                if !LocationJitterFilter.isKnownProfile(parts[2]) {
                    fail(scenario, lineNumber, "unknown profile \(parts[2])")
                }
                filter = next
                records = 0
                segments = 0
                scenarios += 1

            case "fix":
                guard let filter = filter, let arrow = line.range(of: "=>") else {
                    fail(scenario, lineNumber, "fix outside a scenario")
                    continue
                }
                let input = line[..<arrow.lowerBound].split(separator: " ").map(String.init)
                let expect = line[arrow.upperBound...].split(separator: " ").map(String.init)
                let time = ms(input[1])
                var now = time
                for token in input.dropFirst(7) where token.hasPrefix("now=") {
                    now = ms(String(token.dropFirst(4)))
                }
                let north = Double(input[2])!
                let east = Double(input[3])!
                let lat = originLat + north / metersPerDegree
                let lon = originLon + east / (metersPerDegree * cos(originLat * .pi / 180))
                let result = filter.process(
                    LocationJitterFilter.Fix(latitude: lat, longitude: lon, accuracy: num(input[4]),
                                             speed: num(input[5]), speedAccuracy: num(input[6]), timeMs: time),
                    nowMs: now)
                fixes += 1
                if result.record { records += 1 }
                if result.startSegment { segments += 1 }

                if expect[0] == "?" {
                    fail(scenario, lineNumber, "unresolved expectation (run the Java test with --print)")
                    continue
                }
                if expect[0] != result.decision.rawValue {
                    fail(scenario, lineNumber, "expected \(expect[0]) but got \(result.decision.rawValue)")
                }
                var wantRecord = false
                var wantSegment = false
                for token in expect.dropFirst() {
                    if token == "record" {
                        wantRecord = true
                    } else if token == "segment" {
                        wantSegment = true
                    } else if token == "display" && !result.moveDisplay {
                        fail(scenario, lineNumber, "expected the dot to move")
                    } else if token == "nodisplay" && result.moveDisplay {
                        fail(scenario, lineNumber, "expected the dot to stay")
                    } else if token.hasPrefix("speed=") {
                        let want = Double(token.dropFirst(6))!
                        if abs(want - result.speedMps) > 0.05 {
                            fail(scenario, lineNumber, "expected speed \(want) but got \(result.speedMps)")
                        }
                    }
                }
                if wantRecord != result.record { fail(scenario, lineNumber, "record flag is \(result.record)") }
                if wantSegment != result.startSegment { fail(scenario, lineNumber, "segment flag is \(result.startSegment)") }

            case "status":
                let actual = filter?.gpsStatus(nowMs: ms(parts[1])) ?? ""
                if parts[2] != actual { fail(scenario, lineNumber, "expected status \(parts[2]) but got \(actual)") }

            case "finish":
                let actual = filter?.finishPoint() == nil ? "none" : "record"
                if parts[1] != actual { fail(scenario, lineNumber, "expected finish \(parts[1]) but got \(actual)") }

            case "records":
                if Int(parts[1]) != records { fail(scenario, lineNumber, "expected \(parts[1]) records but got \(records)") }

            case "segments":
                if Int(parts[1]) != segments { fail(scenario, lineNumber, "expected \(parts[1]) segments but got \(segments)") }

            case "end":
                filter = nil

            default:
                fail(scenario, lineNumber, "unknown directive \(parts[0])")
            }
        }

        if scenarios == 0 || fixes == 0 { fail("", 0, "no scenarios were run") }
        precondition(failures == 0, "\(failures) location filter check(s) failed")
        print("iOS location filter: \(scenarios) scenarios, \(fixes) fixes passed")
    }
}
