"""Compile and execute the actual stopPathTracking body with a minimal host."""
from pathlib import Path
import subprocess
import tempfile

source = Path('src/ios/MapboxPlugin.swift').read_text()
start = source.index('    func stopPathTracking(')
end = source.index('    @objc(pausePathTracking:)', start)
method = source[start:end]
host = '''
import Foundation
import CoreLocation
class CDVInvokedUrlCommand {}
class TestPlugin {
    var rememberedCommands = 0
    func rememberCommand(_ command: CDVInvokedUrlCommand) { rememberedCommands += 1 }
    var isPathTrackingActive = true
    var isPathTrackingPaused = false
    var pathTrackingStartTime = Date().timeIntervalSince1970
    var pathPausedTotal: TimeInterval = 0
    var pathPauseStart: TimeInterval = 0
    var pathPoints: [CLLocationCoordinate2D] = []
    var pathSegments: [[CLLocationCoordinate2D]] = []
    var currentSegment: [CLLocationCoordinate2D] = []
    var pathAnnotations: [Any] = []
    var currentSegmentAnnotation: Any? = nil
    var isUserTrackingEnabled = false
    var finishPoints = 0
    func appendPathFinishPoint() { finishPoints += 1 }
    var result: [String: Any] = [:]
    func runForSession(_ work: () -> Void) { work() }
    func sendError(_ error: String, _ command: CDVInvokedUrlCommand) { fatalError(error) }
    func sendSuccess(_ payload: [String: Any], _ command: CDVInvokedUrlCommand) { result = payload }
'''
checks = '''
}
for count in 0...2 {
    let plugin = TestPlugin()
    plugin.pathPoints = (0..<count).map { CLLocationCoordinate2D(latitude: Double($0) * 0.01, longitude: 0) }
    // Recording keeps every point in the open segment, which stop folds into pathSegments.
    plugin.currentSegment = plugin.pathPoints
    plugin.stopPathTracking(command: CDVInvokedUrlCommand())
    precondition(plugin.rememberedCommands == 1)
    precondition(!plugin.isPathTrackingActive)
    precondition((plugin.result["points"] as! [[String: Double]]).count == count)
    let distance = plugin.result["distance"] as! Double
    precondition(count < 2 ? distance == 0 : distance > 0)
}
do {
    // Two walks about 110 km apart: distance covers only the walks, never the gap,
    // and the 40 s spent paused is not part of the 100 s session.
    let plugin = TestPlugin()
    let first = [CLLocationCoordinate2D(latitude: 0, longitude: 0), CLLocationCoordinate2D(latitude: 0.01, longitude: 0)]
    let second = [CLLocationCoordinate2D(latitude: 1, longitude: 0), CLLocationCoordinate2D(latitude: 1.01, longitude: 0)]
    plugin.pathPoints = first + second
    plugin.pathSegments = [first]
    plugin.currentSegment = second
    plugin.pathTrackingStartTime = Date().timeIntervalSince1970 - 100
    plugin.pathPausedTotal = 40
    plugin.stopPathTracking(command: CDVInvokedUrlCommand())
    let distance = plugin.result["distance"] as! Double
    precondition(distance > 2000 && distance < 2500)
    let duration = plugin.result["duration"] as! Double
    precondition(duration > 59000 && duration < 62000)
    precondition(plugin.result["segmentCount"] as! Int == 2)
    precondition(plugin.finishPoints == 0, "No live fix to finish on without tracking")
}
do {
    // While tracking, stop first adds the user's real end point (see LocationJitterFilter).
    let plugin = TestPlugin()
    plugin.isUserTrackingEnabled = true
    plugin.stopPathTracking(command: CDVInvokedUrlCommand())
    precondition(plugin.finishPoints == 1)
    plugin.isPathTrackingActive = true
    plugin.isPathTrackingPaused = true
    plugin.stopPathTracking(command: CDVInvokedUrlCommand())
    precondition(plugin.finishPoints == 1, "A paused recording already ended at its pause")
}
print("Actual iOS stopPathTracking: zero, one, two points and a pause gap passed")
'''
with tempfile.TemporaryDirectory() as directory:
    swift = Path(directory) / 'main.swift'
    binary = Path(directory) / 'path-test'
    swift.write_text(host + method + checks)
    subprocess.run(['swiftc', str(swift), '-o', str(binary)], check=True)
    subprocess.run([str(binary)], check=True)
