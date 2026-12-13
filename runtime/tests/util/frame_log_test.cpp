// The debug log's frame files (util/frame_log.h): what ends up on disk, when, and what is dropped.
#include <chrono>
#include <cstdint>
#include <filesystem>
#include <fstream>
#include <random>
#include <string>
#include <thread>
#include <vector>

#include "doctest.h"
#include "util/frame_log.h"

using namespace sr;
namespace fs = std::filesystem;

namespace {

// A fresh, empty directory under the system temp directory, removed when the test ends.
struct TempDir {
    fs::path path;
    TempDir() {
        std::random_device rd;
        path = fs::temp_directory_path() / ("sr_frame_log_" + std::to_string(rd()) + std::to_string(rd()));
        fs::create_directories(path);
    }
    ~TempDir() {
        std::error_code ec;
        fs::remove_all(path, ec);
    }
};

std::vector<std::string> lines_of(const fs::path& p) {
    std::ifstream in(p, std::ios::binary);
    std::vector<std::string> out;
    for (std::string line; std::getline(in, line);) out.push_back(line);
    return out;
}

size_t count_frames(const fs::path& p) {
    size_t n = 0;
    for (const std::string& line : lines_of(p)) n += line.rfind("F,", 0) == 0;
    return n;
}

FrameSample sample(int64_t frame) {
    FrameSample s{};
    s.frame = frame;
    return s;
}

}  // namespace

TEST_CASE("frame log writes the columns, then the lines in order") {
    TempDir dir;
    {
        FrameLog log(dir.path);
        log.event("start", 5, -2000);
        log.frame(FrameSample{1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19});
        log.shown(ShownSample{1, 70, 80});
    }
    const std::vector<std::string> expected = {
        "#F,frame,vsync_us,period_us,present_us,late_us,audio_us,step_us,build_us,draw_us,swap_us,cpu_us,wait_us,core,time_ms,"
        "delta_us,sprites,touches,xruns,dropped",
        "#P,frame,gpu_done_us,shown_us",
        "#E,mono_us,time_ms,what",
        "E,5,-2000,start",
        "F,1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,17,18,19",
        "P,1,70,80",
    };
    CHECK(lines_of(dir.path / "attempt-001.csv") == expected);
}

TEST_CASE("frame log reaches the file while it is still open") {
    TempDir dir;
    FrameLog log(dir.path);
    log.frame(sample(1));
    size_t written = 0;
    for (int i = 0; i < 200 && written == 0; ++i) {
        std::this_thread::sleep_for(std::chrono::milliseconds(10));
        written = count_frames(dir.path / "attempt-001.csv");
    }
    CHECK(written == 1);
}

TEST_CASE("frame log starts a new file per attempt and continues the numbering") {
    TempDir dir;
    {
        FrameLog log(dir.path);
        log.frame(sample(1));
        log.next_attempt();
        log.frame(sample(2));
    }
    CHECK(count_frames(dir.path / "attempt-001.csv") == 1);
    CHECK(count_frames(dir.path / "attempt-002.csv") == 1);
    {
        FrameLog log(dir.path);
        log.frame(sample(3));
    }
    CHECK(count_frames(dir.path / "attempt-002.csv") == 1);
    CHECK(count_frames(dir.path / "attempt-003.csv") == 1);
}

TEST_CASE("frame log drops the oldest attempts past the limit, never the current one") {
    TempDir dir;
    {
        FrameLog log(dir.path, 2000);
        for (int attempt = 0; attempt < 4; ++attempt) {
            if (attempt > 0) log.next_attempt();
            for (int i = 0; i < 20; ++i) log.frame(sample(i));
        }
    }
    CHECK_FALSE(fs::exists(dir.path / "attempt-001.csv"));
    CHECK(count_frames(dir.path / "attempt-004.csv") == 20);

    TempDir small;
    {
        FrameLog log(small.path, 10);  // even the current attempt is over the limit
        for (int i = 0; i < 20; ++i) log.frame(sample(i));
    }
    CHECK(count_frames(small.path / "attempt-001.csv") == 20);
}

TEST_CASE("frame log without a directory stays silent") {
    TempDir dir;
    const fs::path missing = dir.path / "missing" / "nested";
    {
        FrameLog log(missing);
        log.frame(sample(1));
        log.next_attempt();
        log.frame(sample(2));
    }
    CHECK_FALSE(fs::exists(dir.path / "missing"));
}

TEST_CASE("frame log counts lost lines") {
    constexpr int kPushed = 20000;
    TempDir dir;
    {
        FrameLog log(dir.path);
        for (int i = 0; i < kPushed; ++i) log.frame(sample(i));
        // The ring has to have room again before the last line can say how many were lost.
        std::this_thread::sleep_for(std::chrono::milliseconds(600));
        log.event("end", 1, 1);
    }
    int64_t lost = 0;
    for (const std::string& line : lines_of(dir.path / "attempt-001.csv")) {
        if (line.rfind("E,", 0) != 0 || line.size() < 5 || line.substr(line.size() - 5) != ",lost") continue;
        const size_t second = line.find(',', 2);
        lost += std::stoll(line.substr(second + 1));
    }
    CHECK(lost > 0);
    CHECK(int64_t(count_frames(dir.path / "attempt-001.csv")) + lost == kPushed);
}
