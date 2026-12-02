import Foundation

/// Owned by one JS runtime. The native host opens a scope per page on the main actor
/// and passes its opaque id to that page. Outbound frames include the same scope.
@objc(NativeRPCJSRuntime)
public final class NativeRPCJSRuntime: NSObject, @unchecked Sendable {
    private struct Session {
        let connection: CallbackConnection
        let syncMethods: Set<String>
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
        var syncMethods: Set<String> = []
        do {
            for name in Set(syncServices) {
                let holder = try connection.stub!.holder(named: name)
                for method in holder.definition.callerFunctions.keys {
                    syncMethods.insert("\(name).\(method)")
                }
            }
        } catch {
            connection.close()
            throw error
        }
        lock.withLock { sessions[id] = Session(connection: connection, syncMethods: syncMethods, emit: emit) }
        NativeRPCFFIRuntime.shared.attachConnection(scope: id, connection: connection, syncMethods: syncMethods)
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
    /// Parses each incoming JSON frame once and routes both sync and async calls through `NativeRPCStub`.
    @objc(dispatchScope:frame:synchronous:)
    public func dispatch(scope: String, frame: String, synchronous: Bool) -> String {
        var requestID = ""
        do {
            let parsed = try NativeRPCMessageParser.parse(Data(frame.utf8))
            switch parsed {
            case .call(let req): requestID = req.id
            case .subscribe(let req): requestID = req.id
            case .unsubscribe(let req): requestID = req.id
            }

            let session = lock.withLock { sessions[scope] }
            guard let session, session.connection.isActive, let stub = session.connection.stub else {
                throw NativeRPCError.connectionError("Connection closed")
            }

            if !synchronous {
                stub.handleParsedMessage(parsed)
                return ""
            }

            guard case .call(let request) = parsed else {
                throw NativeRPCError.invalidRequest("Synchronous dispatch only supports method calls")
            }
            let result = try stub.handleParsedCallSync(request, allowedMethods: session.syncMethods) ?? NSNull()
            return try Self.encode(["id": request.id, "result": result])
        } catch {
            let rpc = error as? NativeRPCError ?? NativeRPCError.internalError(error.localizedDescription)
            return (try? Self.encode(["id": requestID, "error": ["code": rpc.code, "message": rpc.message]])) ?? "{}"
        }
    }

    @MainActor @objc public func close(_ scope: String) {
        guard let session = lock.withLock({ sessions.removeValue(forKey: scope) }) else { return }
        NativeRPCFFIRuntime.shared.detachConnection(scope: scope)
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
