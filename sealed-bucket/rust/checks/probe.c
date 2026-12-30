// Links the four exported calls into an otherwise empty program, so the dead-stripped size difference is what an app pays.
extern void uniffi_gcb_ffi_fn_func_open_object(void);
extern void uniffi_gcb_ffi_fn_func_seal_object(void);
extern void uniffi_gcb_ffi_fn_func_derive_key(void);
extern void uniffi_gcb_ffi_fn_func_sign_request(void);
void *keep[] = { uniffi_gcb_ffi_fn_func_open_object, uniffi_gcb_ffi_fn_func_seal_object, uniffi_gcb_ffi_fn_func_derive_key, uniffi_gcb_ffi_fn_func_sign_request };
int main(void) { return keep[0] == 0; }
