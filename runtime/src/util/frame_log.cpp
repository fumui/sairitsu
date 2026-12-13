#include "util/frame_log.h"

#if defined(__linux__)
#include <sys/resource.h>
#endif

#include <algorithm>
#include <charconv>
#include <chrono>
#include <cinttypes>
#include <cstdio>
#include <cstring>
#include <string>
#include <system_error>

namespace sr {

namespace {

constexpr auto kPass = std::chrono::milliseconds(250);

constexpr char kHeader[] =
    "#F,frame,vsync_us,period_us,present_us,late_us,audio_us,step_us,build_us,draw_us,swap_us,cpu_us,wait_us,core,time_ms,"
    "delta_us,sprites,touches,xruns,dropped\n"
    "#P,frame,gpu_done_us,shown_us\n"
    "#E,mono_us,time_ms,what\n";

std::string file_name(int number) {
    char text[32];
    std::snprintf(text, sizeof text, "attempt-%03d.csv", number);
    return text;
}

// The number in an attempt file's name; 0 for any other file.
int file_number(const std::filesystem::path& path) {
    constexpr size_t kPrefix = sizeof "attempt-" - 1;
    const std::string name = path.filename().string();
    int number = 0;
    if (name.size() > kPrefix) std::from_chars(name.data() + kPrefix, name.data() + name.size(), number);
    return number > 0 && name == file_name(number) ? number : 0;
}

}  // namespace

FrameLog::FrameLog(std::filesystem::path dir, uint64_t max_bytes)
    : dir_(std::move(dir)), max_bytes_(max_bytes), ring_(kRing) {
    static_assert(sizeof(FrameSample) == kColumns * sizeof(int64_t) && kColumns == 19);
    std::vector<std::pair<int, uint64_t>> found;
    std::error_code ec;
    for (std::filesystem::directory_iterator it(dir_, ec), end; !ec && it != end; it.increment(ec)) {
        const int number = file_number(it->path());
        if (number == 0) continue;
        std::error_code size_ec;
        const uintmax_t size = it->file_size(size_ec);
        found.emplace_back(number, size_ec ? 0 : uint64_t(size));
    }
    std::sort(found.begin(), found.end());
    for (const auto& [number, size] : found) older_.emplace_back(dir_ / file_name(number), size);
    if (!found.empty()) number_ = found.back().first + 1;
    writer_ = std::thread([this] { run(); });
}

FrameLog::~FrameLog() {
    {
        std::lock_guard<std::mutex> lock(mutex_);
        stopping_ = true;
    }
    wake_.notify_one();
    writer_.join();
}

void FrameLog::frame(const FrameSample& s) noexcept {
    Line line{'F', nullptr, {}};
    std::memcpy(line.v, &s, sizeof s);
    push(line, s.vsync_us);
}

void FrameLog::shown(const ShownSample& s) noexcept {
    push(Line{'P', nullptr, {s.frame, s.gpu_done_us, s.shown_us}}, s.shown_us);
}

void FrameLog::event(const char* what, int64_t mono_us, int64_t time_ms) noexcept {
    push(Line{'E', what, {mono_us, time_ms}}, mono_us);
}

void FrameLog::next_attempt() noexcept {
    next_pending_ = true;  // goes in front of the next line
}

void FrameLog::push(const Line& line, int64_t mono_us) noexcept {
    size_t head = head_.load(std::memory_order_relaxed);
    const size_t free = kRing - (head - tail_.load(std::memory_order_acquire));
    const size_t needed = 1 + (lost_ > 0 ? 1 : 0) + (next_pending_ ? 1 : 0);
    if (free < needed) {
        ++lost_;
        return;
    }
    if (lost_ > 0) ring_[head++ % kRing] = Line{'E', "lost", {mono_us, lost_}};
    if (next_pending_) ring_[head++ % kRing] = Line{'N', nullptr, {}};
    ring_[head++ % kRing] = line;
    lost_ = 0;
    next_pending_ = false;
    head_.store(head, std::memory_order_release);
}

void FrameLog::run() {
#if defined(__linux__)
    setpriority(PRIO_PROCESS, 0, 10);  // this thread only: the log gives way to the game
#endif
    for (bool last = false; !last;) {
        {
            std::unique_lock<std::mutex> lock(mutex_);
            last = wake_.wait_for(lock, kPass, [this] { return stopping_; });
        }
        // Nothing may leave the thread (a failed allocation, say): the pass is skipped instead.
        try {
            drain();
        } catch (...) {
        }
    }
}

void FrameLog::drain() {
    const size_t head = head_.load(std::memory_order_acquire);
    size_t tail = tail_.load(std::memory_order_relaxed);
    if (tail == head) return;
    for (; tail != head; tail_.store(++tail, std::memory_order_release)) write(ring_[tail % kRing]);
    if (file_.is_open() && !file_.flush()) file_.close();  // full storage: the rest of this attempt is dropped
    trim();
}

void FrameLog::write(const Line& line) {
    if (line.kind == 'N') {
        if (tried_) {
            if (file_.is_open()) file_.close();
            older_.emplace_back(dir_ / file_name(number_), bytes_);
            ++number_;
            bytes_ = 0;
            tried_ = false;
        }
        return;
    }
    if (!tried_) open();
    if (!file_.is_open()) return;

    char text[512];
    size_t size = 0;
    text[size++] = line.kind;
    const size_t columns = line.kind == 'F' ? kColumns : line.kind == 'P' ? 3 : 2;
    for (size_t i = 0; i < columns; ++i)
        size += size_t(std::snprintf(text + size, sizeof text - size, ",%" PRId64, line.v[i]));
    if (line.what != nullptr) size += size_t(std::snprintf(text + size, sizeof text - size, ",%.32s", line.what));
    text[size++] = '\n';
    file_.write(text, std::streamsize(size));
    bytes_ += size;
}

void FrameLog::open() {
    tried_ = true;
    file_.clear();
    file_.open(dir_ / file_name(number_), std::ios::binary | std::ios::trunc);
    if (!file_.is_open()) return;
    file_.write(kHeader, sizeof kHeader - 1);
    bytes_ = sizeof kHeader - 1;
}

void FrameLog::trim() {
    uint64_t total = bytes_;
    for (const auto& [path, size] : older_) total += size;
    while (total > max_bytes_ && !older_.empty()) {
        std::error_code ec;
        std::filesystem::remove(older_.front().first, ec);
        total -= older_.front().second;
        older_.erase(older_.begin());
    }
}

}  // namespace sr
