#import <NativeRPCSpec/NativeRPCSpec.h>
#import <React/RCTInvalidating.h>
#import <UIKit/UIKit.h>
#import "NativeRPCKit-Swift.h"

#ifdef NRPC_SCHEMA_HEADER
#include "../cpp/NativeRPCJSI.h"
#include NRPC_SCHEMA_HEADER
#endif

@interface RCTNativeRPC : NativeRPCSpecBase <NativeRPCSpec, RCTInvalidating>
@end

@implementation RCTNativeRPC {
  NativeRPCJSRuntime *_runtime;
  BOOL _invalidated; // Main queue only.
}

#ifdef NRPC_SCHEMA_HEADER
- (void)installJSIBindingsWithRuntime:(facebook::jsi::Runtime &)runtime
                          callInvoker:(const std::shared_ptr<facebook::react::CallInvoker> &)invoker {
  nativerpc::installNativeRPCBinary(runtime, invoker, nativerpc::generated::registry());
}
#endif

RCT_EXPORT_MODULE(NativeRPC)
@synthesize viewRegistry_DEPRECATED = _viewRegistry_DEPRECATED;

+ (BOOL)requiresMainQueueSetup { return NO; }

- (instancetype)init {
  if ((self = [super init])) {
    _runtime = [NativeRPCJSRuntime new];
  }
  return self;
}

- (void)open:(double)viewTag syncServices:(NSArray *)services
     resolve:(RCTPromiseResolveBlock)resolve reject:(RCTPromiseRejectBlock)reject {
  dispatch_async(dispatch_get_main_queue(), ^{
    UIView *view = [self.viewRegistry_DEPRECATED viewForReactTag:@(viewTag)];
    if (!view || self->_invalidated) {
      reject(@"surface_unavailable", @"The owning React view is unavailable", nil);
      return;
    }
    UIResponder *owner = view;
    while (owner && ![owner isKindOfClass:UIViewController.class]) owner = owner.nextResponder;
    NSError *error = nil;
    __weak RCTNativeRPC *weakSelf = self;
    NSString *scope = [self->_runtime openReactView:view controller:(UIViewController *)owner
        syncServices:services emit:^(NSString *scopeId, NSString *frame) {
          dispatch_async(dispatch_get_main_queue(), ^{
            RCTNativeRPC *module = weakSelf;
            if (module && !module->_invalidated) [module emitOnFrame:@{@"scope": scopeId, @"frame": frame}];
          });
        } error:&error];
    if (scope) resolve(scope);
    else reject(@"open_failed", error.localizedDescription, error);
  });
}

- (NSString *)dispatch:(NSString *)scope frame:(NSString *)frame synchronous:(BOOL)synchronous {
  return [_runtime dispatchScope:scope frame:frame synchronous:synchronous];
}

- (void)close:(NSString *)scope resolve:(RCTPromiseResolveBlock)resolve reject:(RCTPromiseRejectBlock)reject {
  dispatch_async(dispatch_get_main_queue(), ^{
    [self->_runtime close:scope];
    resolve(nil);
  });
}

- (void)invalidate {
  dispatch_async(dispatch_get_main_queue(), ^{
    self->_invalidated = YES;
    [self->_runtime closeAll];
  });
}

- (std::shared_ptr<facebook::react::TurboModule>)getTurboModule:(const facebook::react::ObjCTurboModule::InitParams &)params {
  return std::make_shared<facebook::react::NativeRPCSpecJSI>(params);
}
@end
