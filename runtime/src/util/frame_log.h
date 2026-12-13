#pragma once

#include <atomic>
#include <condition_variable>
#include <cstdint>
#include <filesystem>
#include <fstream>
#include <mutex>
#include <thread>
#include <utility>
#include <vector>

namespace sr {

// One drawn frame. The fields are the columns of an attempt file's "F" lines, in order. `_us` values are CLOCK_MONOTONIC
// microseconds or durations; -1 means unknown.
struct FrameSample {
    int64_t frame, vsync_us, period_us;
    int64_t present_us;  // the expected present time minus the vsync
    int64_t late_us;     // when the frame's work began, after its vsync
    int64_t audio_us;    // from there to the step: the audio clock, and pause, resume and retry
    int64_t step_us, build_us, draw_us, swap_us;
    int64_t cpu_us, wait_us;  // the thread's CPU time and run-queue wait since the previous frame began
    int64_t core, time_ms, delta_us;
    int64_t sprites, touches, xruns, dropped;
};

// When the GPU finished an earlier frame and when it reached the screen ("P" lines).
struct ShownSample {
    int64_t frame, gpu_done_us, shown_us;
};

// The debug log's frame files: `attempt-001.csv`, `attempt-002.csv`, ... in one directory, numbered on from the files
// already there. The render thread puts lines into a ring that never blocks; a background thread writes them out every
// 250 ms, so a crash loses about that much and storage never holds up a frame. Nothing here reports an error: without a
// writable directory the lines go nowhere.
class FrameLog {
public:
    static constexpr uint64_t kMaxBytes = 40ull << 20;  // all attempts together; the oldest go first

    explicit FrameLog(std::filesystem::path dir, uint64_t max_bytes = kMaxBytes);
    ~FrameLog();  // writes what is queued, joins the writer

    FrameLog(const FrameLog&) = delete;
    FrameLog& operator=(const FrameLog&) = delete;

    // One producer thread. These never block, allocate or throw; a full ring drops the line, and the next one that fits
    // is preceded by an "E" line named `lost` with the count in the time column.
    void frame(const FrameSample& s) noexcept;
    void shown(const ShownSample& s) noexcept;
    // `what`: a string literal.
    void event(const char* what, int64_t mono_us, int64_t time_ms) noexcept;
    // Later lines go to a new file.
    void next_attempt() noexcept;

private:
    static constexpr size_t kRing = 4096;  // about 30 s of frames
    static constexpr size_t kColumns = sizeof(FrameSample) / sizeof(int64_t);
    struct Line {
        char kind;  // 'F', 'P', 'E', or 'N' (the next attempt starts)
        const char* what;
        int64_t v[kColumns];
    };

    void push(const Line& line, int64_t mono_us) noexcept;
    void run();
    void drain();
    void write(const Line& line);
    void open();
    void trim();

    const std::filesystem::path dir_;
    const uint64_t max_bytes_;

    std::vector<Line> ring_;
    std::atomic<size_t> head_{0}, tail_{0};  // written by the producer and the writer; they only grow
    int64_t lost_ = 0;                       // producer
    bool next_pending_ = false;              // producer: an 'N' that did not fit yet

    // Writer thread.
    std::ofstream file_;
    bool tried_ = false;  // this attempt's file was opened, or could not be
    int number_ = 1;
    uint64_t bytes_ = 0;                                              // of the current file
    std::vector<std::pair<std::filesystem::path, uint64_t>> older_;  // the other attempts, oldest first

    std::mutex mutex_;  // guards stopping_; the producer never takes it
    std::condition_variable wake_;
    bool stopping_ = false;
    std::thread writer_;
};

}  // namespace sr
