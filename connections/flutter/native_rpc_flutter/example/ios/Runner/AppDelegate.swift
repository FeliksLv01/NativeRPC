import Flutter
import UIKit
import NativeRPCKit
import native_rpc_flutter

@main
@objc class AppDelegate: FlutterAppDelegate, FlutterImplicitEngineDelegate {
  override func application(
    _ application: UIApplication,
    didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]?
  ) -> Bool {
    NativeRPCServiceCenter.shared.autoScan()
    #if targetEnvironment(simulator)
    // Flutter CLI builds can target host macro executables at the simulator SDK.
    NativeRPCServiceCenter.shared.register(CounterRPCService.self)
    #endif

    return super.application(application, didFinishLaunchingWithOptions: launchOptions)
  }

  func didInitializeImplicitFlutterEngine(_ engineBridge: FlutterImplicitEngineBridge) {
    GeneratedPluginRegistrant.register(with: engineBridge.pluginRegistry)
    guard let registrar = engineBridge.pluginRegistry.registrar(forPlugin: "ExampleWebView") else { return }
    let channel = FlutterMethodChannel(
      name: "com.nativerpc.example/webview",
      binaryMessenger: registrar.messenger()
    )

    channel.setMethodCallHandler { [weak self, weak registrar] (call, result) in
      guard let self = self, let controller = registrar?.viewController as? FlutterViewController else {
        result(FlutterError(code: "NO_CONTROLLER", message: "Controller deallocated", details: nil))
        return
      }

      switch call.method {
      case "openWebView":
        self.openWebViewPage(controller: controller, arguments: call.arguments, result: result)
      default:
        result(FlutterMethodNotImplemented)
      }
    }
  }

  private func openWebViewPage(controller: FlutterViewController, arguments: Any?, result: @escaping FlutterResult) {
    let webViewPage = WebViewPage()
    if let args = arguments as? [String: Any], let url = args["url"] as? String {
      webViewPage.urlString = url
    }

    let navController = UINavigationController(rootViewController: webViewPage)
    navController.modalPresentationStyle = .fullScreen
    controller.present(navController, animated: true) {
      result(nil)
    }
  }
}
