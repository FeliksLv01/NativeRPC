#pragma once
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif
typedef void (*nrpc_binary_callback)(int64_t token, int32_t status, uint8_t *data, int32_t size);
char *nrpc_ffi_open(const char *sync_services_csv);
uint8_t *nrpc_ffi_call_binary_sync(const char *scope, const char *service, const char *method,
                                   const uint8_t *data, int32_t size, int32_t *length, int32_t *status);
void nrpc_ffi_call_binary_async(const char *scope, const char *service, const char *method,
                                const uint8_t *data, int32_t size, int64_t token, nrpc_binary_callback callback);
void nrpc_ffi_close(const char *scope);
void nrpc_ffi_free(uint8_t *ptr);
void nrpc_ffi_free_cstr(char *ptr);
#ifdef __cplusplus
}
#endif
