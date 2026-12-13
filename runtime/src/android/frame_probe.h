#pragma once

#include <EGL/egl.h>
#include <EGL/eglext.h>

#include <array>
#include <cstddef>
#include <cstdint>

#include "util/frame_log.h"

namespace sr::android {

// What the debug log reads about the render thread and its frames. Used on the render thread only, and only while a
// FrameLog is there.

// The calling thread's CPU time and the time it was ready to run but waited for a CPU, both since it started.
class ThreadClock {
public:
    struct Reading {
        int64_t cpu_us = 0;
        int64_t wait_us = -1;  // -1: the kernel doesn't say
    };
    ThreadClock() = default;
    ~ThreadClock();
    ThreadClock(const ThreadClock&) = delete;
    ThreadClock& operator=(const ThreadClock&) = delete;

    Reading read();

private:
    int fd_ = -1;  // the thread's schedstat, kept open
    bool opened_ = false;
};

// When the GPU finished each frame and when it was on screen (EGL_ANDROID_get_frame_timestamps). The driver knows this a
// few frames later, so the frames wait in a short queue. Does nothing without the extension.
class ShownTimes {
public:
    // A new window surface; frames of the old one are forgotten.
    void attach(EGLDisplay display, EGLSurface surface);
    // Right before eglSwapBuffers of our frame number `frame`.
    void before_swap(int64_t frame);
    // Logs the earlier frames whose times are known by now (two per call at most).
    void poll(FrameLog& log);

private:
    struct Pending {
        EGLuint64KHR id;
        int64_t frame;
    };
    static constexpr size_t kPending = 16;
    static constexpr int64_t kAskAfter = 4, kGiveUpAfter = 12;  // frames

    PFNEGLGETNEXTFRAMEIDANDROIDPROC next_id_ = nullptr;
    PFNEGLGETFRAMETIMESTAMPSANDROIDPROC timestamps_ = nullptr;
    EGLDisplay display_ = EGL_NO_DISPLAY;
    EGLSurface surface_ = EGL_NO_SURFACE;
    std::array<Pending, kPending> pending_{};
    size_t first_ = 0, count_ = 0;
    int64_t newest_ = 0;
    bool on_ = false;
};

}  // namespace sr::android
