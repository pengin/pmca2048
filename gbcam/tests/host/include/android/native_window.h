/* Host-test stand-in for the NDK header: there is never a window, so the
 * frontend uses the copyFrame() path. */
#ifndef HOST_NATIVE_WINDOW_H
#define HOST_NATIVE_WINDOW_H
#include <stdint.h>

typedef struct ANativeWindow ANativeWindow;
typedef struct {
    int32_t width, height, stride, format;
    void *bits;
    uint32_t reserved[6];
} ANativeWindow_Buffer;

#define WINDOW_FORMAT_RGB_565 4
#define ANativeWindow_lock(w, b, r) (-1)
#define ANativeWindow_unlockAndPost(w) (0)
#define ANativeWindow_release(w) ((void)0)
#define ANativeWindow_setBuffersGeometry(w, x, y, f) (0)
#endif
