import XCTest
import NativeRPCKit
import native_rpc_flutter

final class RunnerTests: XCTestCase {
  func testPluginChannelNameAndAutoScan() {
    XCTAssertEqual(NativeRPCFlutterPlugin.channelName, "native_rpc")
    NativeRPCServiceCenter.shared.autoScan()
    XCTAssertTrue(NativeRPCServiceCenter.shared.isRegistered(name: "counter"))
  }
}
