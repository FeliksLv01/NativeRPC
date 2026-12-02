#include "NativeRPCJSI.h"
#include "native_rpc_ffi.h"
#include <atomic>
#include <charconv>
#include <mutex>

namespace nativerpc {
namespace {
namespace jsi = facebook::jsi;
using facebook::react::CallInvoker;
constexpr char globalName[] = "__nativeRPCBinary";
using Buffer = std::shared_ptr<uint8_t>;

struct Route {
  std::weak_ptr<CallInvoker> invoker;
  uint64_t generation;
};
std::mutex routeMutex;
std::unordered_map<int64_t, Route> routes;
std::atomic<int64_t> nextToken{1};
std::atomic<uint64_t> nextGeneration{1};

jsi::Value unpack(jsi::Runtime &rt, const TypeDesc &type, const uint8_t *data, int32_t size, int32_t status) {
  if (size < 0 || size_t(size) > maxBinaryBytes || (!data && size)) throw std::invalid_argument("Invalid FFI response");
  if (status) {
    jsi::JSError error(rt, size ? std::string(reinterpret_cast<const char *>(data), size) : "Binary RPC failed");
    error.value().asObject(rt).setProperty(rt, "code", status);
    throw error;
  }
  BinaryReader reader(data, size);
  auto result = decodeJSIValue(rt, reader, type);
  reader.finish();
  return result;
}

struct Pending {
  jsi::Function resolve;
  jsi::Function reject;
  const TypeDesc *result;
};

void completed(int64_t token, int32_t status, uint8_t *data, int32_t size);

class Bridge final : public jsi::HostObject, public std::enable_shared_from_this<Bridge> {
 public:
  Bridge(std::shared_ptr<CallInvoker> invoker, const SchemaRegistry &schema)
      : invoker_(std::move(invoker)), schema_(schema) {}
  ~Bridge() override {
    std::lock_guard<std::mutex> lock(routeMutex);
    for (auto &entry : pending_) routes.erase(entry.first);
  }
  const uint64_t generation = nextGeneration++;
  void deliver(jsi::Runtime &rt, int64_t token, int32_t status, const uint8_t *data, int32_t size) {
    auto pending = pending_.extract(token);
    if (!pending) return;
    auto &p = pending.mapped();
    jsi::Value result;
    try {
      result = unpack(rt, *p.result, data, size, status);
    } catch (const jsi::JSError &error) {
      p.reject.call(rt, error.value());
      return;
    } catch (const std::exception &error) {
      p.reject.call(rt, jsi::JSError(rt, error.what()).value());
      return;
    }
    p.resolve.call(rt, result);
  }
  jsi::Value get(jsi::Runtime &rt, const jsi::PropNameID &key) override {
    auto name = key.utf8(rt);
    bool probe = name == "hasMethod", sync = name == "callSync";
    if (!probe && !sync && name != "callAsync") return jsi::Value::undefined();
    const size_t arity = probe ? 2 : sync ? 4 : 6;
    return jsi::Function::createFromHostFunction(rt, key, arity,
      [weak = weak_from_this(), probe, sync, arity](jsi::Runtime &rt, const jsi::Value &, const jsi::Value *args, size_t count) -> jsi::Value {
        auto self = weak.lock();
        if (!self || count < arity) throw std::invalid_argument("Invalid binary RPC call");
        auto service = args[probe ? 0 : 1].asString(rt).utf8(rt);
        auto method = args[probe ? 1 : 2].asString(rt).utf8(rt);
        auto desc = self->schema_.find(service + "." + method);
        if (probe) {
          if (!desc || count < 3 || args[2].isUndefined()) return desc != nullptr;
          auto hash = args[2].asString(rt).utf8(rt);
          uint64_t expected = 0;
          auto parsed = std::from_chars(hash.data(), hash.data() + hash.size(), expected, 16);
          return hash.size() == 16 && parsed.ec == std::errc{} && parsed.ptr == hash.data() + hash.size() &&
                 expected == desc->layoutHash;
        }
        if (!desc || (sync && !desc->synchronous)) throw std::invalid_argument("Unsupported binary RPC method");
        auto scope = args[0].asString(rt).utf8(rt);
        if (scope.find('\0') != std::string::npos) throw std::invalid_argument("Invalid scope");
        BinaryWriter writer;
        encodeJSIValue(rt, writer, *desc->params, args[3]);
        const auto &input = writer.bytes();
        if (sync) {
          int32_t size = 0, status = 0;
          Buffer output(nrpc_ffi_call_binary_sync(scope.c_str(), service.c_str(), method.c_str(), input.data(),
                                                  static_cast<int32_t>(input.size()), &size, &status), nrpc_ffi_free);
          return unpack(rt, *desc->result, output.get(), size, status);
        }
        auto token = nextToken++;
        auto cancel = jsi::Function::createFromHostFunction(rt, jsi::PropNameID::forAscii(rt, "cancel"), 0,
          [weak, token](jsi::Runtime &, const jsi::Value &, const jsi::Value *, size_t) {
            if (auto host = weak.lock()) host->forget(token);
            return jsi::Value::undefined();
          });
        self->pending_.emplace(token, Pending{args[4].asObject(rt).asFunction(rt), args[5].asObject(rt).asFunction(rt), desc->result});
        {
          std::lock_guard<std::mutex> lock(routeMutex);
          routes.emplace(token, Route{self->invoker_, self->generation});
        }
        nrpc_ffi_call_binary_async(scope.c_str(), service.c_str(), method.c_str(), input.data(),
                                   static_cast<int32_t>(input.size()), token, completed);
        return cancel;
      });
  }
 private:
  std::shared_ptr<CallInvoker> invoker_;
  const SchemaRegistry &schema_;
  // Accessed exclusively on the JS thread. No JSI handles enter the process-wide route table.
  std::unordered_map<int64_t, Pending> pending_;
  void forget(int64_t token) {
    pending_.erase(token);
    std::lock_guard<std::mutex> lock(routeMutex);
    routes.erase(token);
  }
};

void completed(int64_t token, int32_t status, uint8_t *data, int32_t size) {
  Buffer buffer(data, nrpc_ffi_free);
  Route route;
  {
    std::lock_guard<std::mutex> lock(routeMutex);
    auto node = routes.extract(token);
    if (!node) return;
    route = node.mapped();
  }
  if (auto invoker = route.invoker.lock()) {
    invoker->invokeAsync([generation = route.generation, token, status, size, buffer](jsi::Runtime &rt) {
      auto value = rt.global().getProperty(rt, globalName);
      if (!value.isObject()) return;
      auto object = value.asObject(rt);
      if (!object.isHostObject<Bridge>(rt)) return;
      auto host = object.getHostObject<Bridge>(rt);
      if (host->generation == generation) host->deliver(rt, token, status, buffer.get(), size);
    });
  }
}
} // namespace

void installNativeRPCBinary(jsi::Runtime &rt, std::shared_ptr<CallInvoker> invoker, const SchemaRegistry &schema) {
  if (!invoker) throw std::invalid_argument("Missing JS call invoker");
  auto host = std::make_shared<Bridge>(std::move(invoker), schema);
  rt.global().setProperty(rt, globalName, jsi::Object::createFromHostObject(rt, std::move(host)));
}
} // namespace nativerpc
