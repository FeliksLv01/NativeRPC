import Flutter
import Foundation
@_exported import NativeRPCKit
@_spi(Flutter) import NativeRPCKit
import UIKit

/// Establishes a dedicated NativeRPC transport for each Flutter Engine.
public final class NativeRPCFlutterPlugin: NSObject, FlutterPlugin, @unchecked Sendable {
    public static let channelName = "native_rpc"

    private let channel: FlutterBasicMessageChannel
    private let host: @MainActor () -> UIViewController?
    private var connection: NativeRPCConnection?
    private var ffiScope: String?
    private var configureConnectionContext: (@MainActor (NativeRPCContext) -> Void)?

    private init(channel: FlutterBasicMessageChannel, host: @escaping @MainActor () -> UIViewController?) {
        self.channel = channel
        self.host = host
        super.init()
    }

    public static func register(with registrar: FlutterPluginRegistrar) {
        let channel = FlutterBasicMessageChannel(
            name: channelName,
            binaryMessenger: registrar.messenger(),
            codec: FlutterStringCodec.sharedInstance()
        )
        nonisolated(unsafe) weak var weakRegistrar = registrar
        let plugin = NativeRPCFlutterPlugin(
            channel: channel,
            host: { weakRegistrar?.viewController }
        )
        channel.setMessageHandler { [weak plugin] message, reply in
            nonisolated(unsafe) let unsafeMessage = message
            nonisolated(unsafe) let unsafeReply = reply
            MainActor.assumeIsolated {
                plugin?.receive(unsafeMessage, reply: unsafeReply)
            }
        }
        registrar.publish(plugin)
    }

    /// Configures host-specific context values injected on every connection handshake (`reset`).
    @MainActor
    public static func configureContext(
        in registry: FlutterPluginRegistry,
        _ configure: @escaping @MainActor (NativeRPCContext) -> Void
    ) {
        let plugin = registry.valuePublished(byPlugin: "NativeRPCFlutterPlugin") as? NativeRPCFlutterPlugin
        plugin?.configureConnectionContext = configure
    }

    @MainActor
    private func receive(_ message: Any?, reply: @escaping FlutterReply) {
        guard let json = message as? String,
              let data = json.data(using: .utf8),
              let object = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            reply("invalid")
            return
        }

        switch object["control"] as? String {
        case "reset":
            let scope = object["ffiScope"] as? String
            if let scope, scope == ffiScope, connection?.isActive == true {
                reply("ready")
                return
            }
            closeConnection()
            if let scope {
                do {
                    connection = try NativeRPCFFIRuntime.shared.bindFlutter(scope: scope) { [weak self] frame in
                        self?.channel.sendMessage(frame)
                    }
                    ffiScope = scope
                } catch {
                    reply("invalid")
                    return
                }
            } else {
                connection = FlutterRPCConnection(channel: channel)
            }
            if let context = connection?.context {
                configureConnectionContext?(context)
            }
            bindHost()
            reply("ready")
        case "close":
            closeConnection()
            reply("closed")
        default:
            guard let connection, connection.isActive else {
                reply("closed")
                return
            }
            bindHost()
            connection.handleReceivedJSON(object)
            reply("accepted")
        }
    }

    @MainActor
    private func closeConnection() {
        if let ffiScope {
            NativeRPCFFIRuntime.shared.close(ffiScope)
            self.ffiScope = nil
        } else {
            connection?.close()
        }
        connection = nil
    }

    @MainActor
    private func bindHost() {
        let controller = host()
        connection?.updateHost(rootView: controller?.viewIfLoaded, rootViewController: controller)
    }

    public func detachFromEngine(for registrar: FlutterPluginRegistrar) {
        MainActor.assumeIsolated {
            channel.sendMessage("{\"control\":\"closed\"}")
            channel.setMessageHandler(nil)
            configureConnectionContext = nil
            closeConnection()
        }
    }
}

/// Bridges native responses and events back to Dart over the dedicated BasicMessageChannel.
private final class FlutterRPCConnection: NativeRPCConnection, @unchecked Sendable {
    private let channel: FlutterBasicMessageChannel

    init(channel: FlutterBasicMessageChannel) {
        self.channel = channel
        super.init(connectionType: .flutter)
    }

    override func send(_ jsonString: String) {
        DispatchQueue.main.async { [weak self] in
            guard let self, self.isActive else { return }
            self.channel.sendMessage(jsonString)
        }
    }
}
