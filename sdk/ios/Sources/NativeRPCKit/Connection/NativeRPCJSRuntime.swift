import Foundation

/// Owned by one JS runtime. The native host opens a scope per page on the main actor
/// and passes its opaque id to that page. Outbound frames include the same scope.
@objc(NativeRPCJSRuntime)
public final class NativeRPCJSRuntime: NSObject, @unchecked Sendable {
    private struct Session {
        let connection: CallbackConnection
        let functions: [String: AnySyncFunction]
        let emit: @Sendable (String, String) -> Void
    }

    private let lock = NSRecursiveLock()
    private var sessions: [String: Session] = [:]

    @MainActor
    public func open(type: NativeRPCConnectionType, syncServices: [String], view: NativeView? = nil,
                     controller: NativeViewController? = nil,
                     emit: @escaping @Sendable (String, String) -> Void) throws -> String {
        let id = UUID().uuidString
        let connection = CallbackConnection(connectionType: type) { frame in emit(id, frame) }
        connection.updateHost(rootView: view, rootViewController: controller)
        var functions: [String: AnySyncFunction] = [:]
        do {
            for name in Set(syncServices) {
                let holder = try connection.stub!.holder(named: name)
                for (method, function) in holder.definition.callerFunctions {
                    functions["\(name).\(method)"] = function
                }
            }
        } catch {
            connection.close()
            throw error
        }
        lock.withLock { sessions[id] = Session(connection: connection, functions: functions, emit: emit) }
        return id
    }

    #if os(iOS)
    @MainActor @objc(openReactView:controller:syncServices:emit:error:)
    public func openReact(view: NativeView, controller: NativeViewController?, syncServices: [String],
                          emit: @escaping @Sendable (String, String) -> Void) throws -> String {
        try open(type: .reactNative, syncServices: syncServices, view: view, controller: controller, emit: emit)
    }
    #endif

    /// Returns an immediate result/error envelope or an empty acknowledgement for async requests.
    @objc(dispatchScope:frame:synchronous:)
    public func dispatch(scope: String, frame: String, synchronous: Bool) -> String {
        var requestID = ""
        do {
            let message = try JSONSerialization.jsonObject(with: Data(frame.utf8))
            guard let request = message as? [String: Any], let id = request["id"] as? String,
                  let method = request["method"] as? String else { throw NativeRPCError.invalidRequest() }
            requestID = id
            return try lock.withLock {
                guard let session = sessions[scope] else { throw NativeRPCError.connectionError("Connection closed") }
                if !synchronous {
                    session.connection.handleReceivedString(frame)
                    return ""
                }
                guard let function = session.functions[method] else { throw NativeRPCError.methodNotFound(method) }
                let args = request["params"].map { [$0] } ?? []
                guard args.count == function.argumentsCount else { throw NativeRPCError.invalidParams("Wrong argument count") }
                let result = try function.call(args: args) ?? NSNull()
                return try Self.encode(["id": id, "result": result])
            }
        } catch {
            let rpc = error as? NativeRPCError ?? NativeRPCError.internalError(error.localizedDescription)
            return (try? Self.encode(["id": requestID, "error": ["code": rpc.code, "message": rpc.message]])) ?? "{}"
        }
    }

    @MainActor @objc public func close(_ scope: String) {
        guard let session = lock.withLock({ sessions.removeValue(forKey: scope) }) else { return }
        session.connection.close()
        session.emit(scope, #"{"closed":true}"#)
    }

    @MainActor @objc public func closeAll() {
        for id in lock.withLock({ Array(sessions.keys) }) { close(id) }
    }

    private static func encode(_ object: [String: Any]) throws -> String {
        String(decoding: try JSONSerialization.data(withJSONObject: object), as: UTF8.self)
    }
}
