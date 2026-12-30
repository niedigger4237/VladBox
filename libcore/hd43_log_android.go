//go:build android && nf_hd3_vpn

package libcore

/*
#cgo LDFLAGS: -llog
#include <android/log.h>
#include <stdlib.h>
static void hd43_log(const char *s) {
    __android_log_write(ANDROID_LOG_INFO, "HubHD43", s);
}
*/
import "C"
import "unsafe"

func writeHDEvent(line string) {
	if event := hd43Event(line); event != "" {
		s := C.CString(event)
		C.hd43_log(s)
		C.free(unsafe.Pointer(s))
	}
}
