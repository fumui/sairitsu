#include "android/frame_probe.h"

#include <fcntl.h>
#include <unistd.h>

#include <cstdio>
#include <cstring>
#include <ctime>

namespace sr::android {

ThreadClock::~ThreadClock() {
    if (fd_ >= 0) close(fd_);
}

ThreadClock::Reading ThreadClock::read() {
    Reading out;
    timespec cpu{};
    clock_gettime(CLOCK_THREAD_CPUTIME_ID, &cpu);
    out.cpu_us = int64_t(cpu.tv_sec) * 1'000'000 + cpu.tv_nsec / 1000;
    if (!opened_) {
        opened_ = true;
        fd_ = open("/proc/thread-self/schedstat", O_RDONLY | O_CLOEXEC);
    }
    if (fd_ < 0) return out;
    char text[96];
    const ssize_t n = pread(fd_, text, sizeof text - 1, 0);  // "<ns on a CPU> <ns waiting for one> <times run>"
    if (n <= 0) return out;
    text[n] = '\0';
    long long run_ns = 0, wait_ns = 0;
    if (std::sscanf(text, "%lld %lld", &run_ns, &wait_ns) == 2) out.wait_us = wait_ns / 1000;
    return out;
}

void ShownTimes::attach(EGLDisplay display, EGLSurface surface) {
    on_ = false;
    first_ = count_ = 0;
    display_ = display;
    surface_ = surface;
    const char* extensions = eglQueryString(display, EGL_EXTENSIONS);
    if (extensions == nullptr || std::strstr(extensions, "EGL_ANDROID_get_frame_timestamps") == nullptr) return;
    next_id_ = reinterpret_cast<PFNEGLGETNEXTFRAMEIDANDROIDPROC>(eglGetProcAddress("eglGetNextFrameIdANDROID"));
    timestamps_ =
        reinterpret_cast<PFNEGLGETFRAMETIMESTAMPSANDROIDPROC>(eglGetProcAddress("eglGetFrameTimestampsANDROID"));
    if (next_id_ == nullptr || timestamps_ == nullptr) return;
    on_ = eglSurfaceAttrib(display, surface, EGL_TIMESTAMPS_ANDROID, EGL_TRUE) == EGL_TRUE;
}

void ShownTimes::before_swap(int64_t frame) {
    if (!on_) return;
    newest_ = frame;
    EGLuint64KHR id = 0;
    if (next_id_(display_, surface_, &id) != EGL_TRUE) return;
    if (count_ == kPending) {  // cannot happen while poll gives up after kGiveUpAfter frames
        first_ = (first_ + 1) % kPending;
        --count_;
    }
    pending_[(first_ + count_++) % kPending] = Pending{id, frame};
}

void ShownTimes::poll(FrameLog& log) {
    if (!on_) return;
    for (int i = 0; i < 2 && count_ > 0; ++i) {
        const Pending& p = pending_[first_];
        const int64_t age = newest_ - p.frame;
        if (age < kAskAfter) return;
        const EGLint names[2] = {EGL_RENDERING_COMPLETE_TIME_ANDROID, EGL_DISPLAY_PRESENT_TIME_ANDROID};
        EGLnsecsANDROID values[2] = {EGL_TIMESTAMP_INVALID_ANDROID, EGL_TIMESTAMP_INVALID_ANDROID};
        if (timestamps_(display_, surface_, p.id, 2, names, values) == EGL_TRUE && age < kGiveUpAfter &&
            (values[0] == EGL_TIMESTAMP_PENDING_ANDROID || values[1] == EGL_TIMESTAMP_PENDING_ANDROID))
            return;
        log.shown(ShownSample{p.frame, values[0] > 0 ? values[0] / 1000 : -1, values[1] > 0 ? values[1] / 1000 : -1});
        first_ = (first_ + 1) % kPending;
        --count_;
    }
}

}  // namespace sr::android
