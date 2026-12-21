#include <jni.h>
#include <android/log.h>
#include <android/hardware_buffer.h>
#include <android/hardware_buffer_jni.h>
#include <android/native_window.h>
#include <android/native_window_jni.h>
#include <vulkan/vulkan.h>

#include "frayxel_rt_vk.h"

#include <algorithm>
#include <array>
#include <atomic>
#include <cerrno>
#include <chrono>
#include <condition_variable>
#include <csignal>
#include <cstdarg>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <ctime>
#include <deque>
#include <fcntl.h>
#include <mutex>
#include <string>
#include <sys/syscall.h>
#include <thread>
#include <unistd.h>
#include <vector>

#define TAG "FxfgNative"

namespace {

std::mutex gNativeLogMu;
int gNativeLogFd = -1;
std::mutex gCrashMu;
char gCrashPath[512] = {0};
bool gCrashInstalled = false;
char gCrashDiag[256] = {0};
std::atomic<uint64_t> gCrashDiagSeq{0};

void nativeLog(int prio, const char *fmt, ...) {
    char buf[1024];
    va_list ap;
    va_start(ap, fmt);
    vsnprintf(buf, sizeof(buf), fmt, ap);
    va_end(ap);
    __android_log_write(prio, TAG, buf);
    if (gNativeLogFd < 0) return;
    const char *level = prio >= ANDROID_LOG_ERROR ? "E" :
                        prio >= ANDROID_LOG_WARN ? "W" : "I";
    time_t t = time(nullptr);
    struct tm tmv{};
    localtime_r(&t, &tmv);
    char line[1152];
    int n = snprintf(line, sizeof(line), "%02d:%02d:%02d [%s] %s\n",
                     tmv.tm_hour, tmv.tm_min, tmv.tm_sec, level, buf);
    if (n <= 0) return;
    size_t len = (size_t)n < sizeof(line) ? (size_t)n : sizeof(line) - 1;
    std::lock_guard<std::mutex> lk(gNativeLogMu);
    if (gNativeLogFd >= 0) {
        ssize_t ignored = write(gNativeLogFd, line, len);
        (void)ignored;
    }
}

void setCrashDiag(const std::string &s) {
    uint64_t seq = gCrashDiagSeq.load(std::memory_order_relaxed);
    gCrashDiagSeq.store(seq + 1, std::memory_order_relaxed);
    size_t n = s.size() < sizeof(gCrashDiag) - 1 ? s.size() : sizeof(gCrashDiag) - 1;
    if (n > 0) memcpy(gCrashDiag, s.data(), n);
    gCrashDiag[n] = 0;
    gCrashDiagSeq.store(seq + 2, std::memory_order_release);
}

void crashSignalHandler(int sig, siginfo_t *info, void *) {
    int savedErrno = errno;
    if (gCrashPath[0] != 0) {
        int fd = open(gCrashPath, O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0600);
        if (fd >= 0) {
            char diag[sizeof(gCrashDiag)];
            for (int tries = 0; tries < 4; ++tries) {
                uint64_t seq1 = gCrashDiagSeq.load(std::memory_order_acquire);
                memcpy(diag, gCrashDiag, sizeof(diag));
                uint64_t seq2 = gCrashDiagSeq.load(std::memory_order_acquire);
                if (seq1 == seq2 && (seq1 & 1u) == 0) break;
            }
            diag[sizeof(diag) - 1] = 0;
            char buf[768];
            int n = snprintf(buf, sizeof(buf),
                             "=== native FXFG crash report ===\n"
                             "signal=%d code=%d addr=%p pid=%d tid=%ld\n"
                             "last_diag=%s\n",
                             sig, info ? info->si_code : 0,
                             info ? info->si_addr : nullptr,
                             (int)getpid(), (long)syscall(SYS_gettid), diag);
            if (n > 0) {
                size_t len = (size_t)n < sizeof(buf) ? (size_t)n : sizeof(buf) - 1;
                ssize_t ignored = write(fd, buf, len);
                (void)ignored;
            }
            close(fd);
        }
    }
    errno = savedErrno;
    struct sigaction sa{};
    sa.sa_handler = SIG_DFL;
    sigemptyset(&sa.sa_mask);
    sigaction(sig, &sa, nullptr);
    raise(sig);
    _exit(128 + sig);
}

void installAltStack() {
    static thread_local std::array<char, 64 * 1024> stack{};
    stack_t ss{};
    ss.ss_sp = stack.data();
    ss.ss_size = stack.size();
    ss.ss_flags = 0;
    sigaltstack(&ss, nullptr);
}

void initCrashReporter(const char *crashPath, const char *logPath) {
    std::lock_guard<std::mutex> lk(gCrashMu);
    if (logPath && logPath[0] && gNativeLogFd < 0) {
        int fd = open(logPath, O_WRONLY | O_CREAT | O_APPEND | O_CLOEXEC, 0600);
        if (fd >= 0) {
            gNativeLogFd = fd;
        }
    }
    if (crashPath && crashPath[0]) {
        snprintf(gCrashPath, sizeof(gCrashPath), "%s", crashPath);
    }
    if (gCrashInstalled) return;
    installAltStack();
    struct sigaction sa{};
    sa.sa_sigaction = crashSignalHandler;
    sa.sa_flags = SA_SIGINFO | SA_ONSTACK | SA_RESETHAND;
    sigemptyset(&sa.sa_mask);
    const int signals[] = {SIGSEGV, SIGABRT, SIGBUS, SIGFPE, SIGILL};
    bool any = false;
    for (int sig : signals) {
        if (sigaction(sig, &sa, nullptr) == 0) any = true;
    }
    if (any) {
        gCrashInstalled = true;
    }
}

} // namespace

#define LOGI(...) nativeLog(ANDROID_LOG_INFO, __VA_ARGS__)
#define LOGW(...) nativeLog(ANDROID_LOG_WARN, __VA_ARGS__)
#define LOGE(...) nativeLog(ANDROID_LOG_ERROR, __VA_ARGS__)

namespace {

constexpr int kOk = 0;
constexpr int kAlreadyInit = -40;
constexpr int kSessionFailed = -41;
constexpr int kFramegenFailed = -42;
constexpr int kBufferAllocFailed = -43;

constexpr int kMaxOutputs = FX_MAX_OUTPUTS;

struct Frame {
    AHardwareBuffer *ahb = nullptr;
    int64_t timestampNs = 0;
    int64_t pushNs = 0;
};

struct ImportedAhb {
    VkImage image = VK_NULL_HANDLE;
    VkDeviceMemory memory = VK_NULL_HANDLE;
    VkFormat format = VK_FORMAT_UNDEFINED;
    uint32_t width = 0;
    uint32_t height = 0;
};

constexpr int kMaxSlots = 2;

struct FrameSlot {
    VkImage inputCopy = VK_NULL_HANDLE;
    VkDeviceMemory inputCopyMem = VK_NULL_HANDLE;
    std::array<VkImage, kMaxOutputs> outputs{};
    std::array<VkDeviceMemory, kMaxOutputs> outputMems{};
    bool outputsInit = false;
    bool inUse = false;
    bool bypass = false;
    uint32_t multiplier = 2;
    uint32_t validMask = 0;
    int64_t spacingNs = 16'666'667LL;
    int64_t startNs = 0;
    int64_t pushNs = 0;
    double queueMs = 0.0;
    uint64_t serial = 0;
};

struct Renderer {
    VkInstance instance = VK_NULL_HANDLE;
    VkPhysicalDevice gpu = VK_NULL_HANDLE;
    VkDevice device = VK_NULL_HANDLE;
    VkQueue queue = VK_NULL_HANDLE;
    uint32_t queueFamily = UINT32_MAX;
    VkCommandPool commandPool = VK_NULL_HANDLE;
    VkCommandBuffer cmdA = VK_NULL_HANDLE;
    VkCommandBuffer cmdB = VK_NULL_HANDLE;
    VkFence fenceA = VK_NULL_HANDLE;
    VkFence fenceB = VK_NULL_HANDLE;

    PFN_vkCreateAndroidSurfaceKHR pCreateAndroidSurface = nullptr;
    PFN_vkDestroySurfaceKHR pDestroySurface = nullptr;
    PFN_vkGetPhysicalDeviceSurfaceSupportKHR pSurfaceSupport = nullptr;
    PFN_vkGetPhysicalDeviceSurfaceCapabilitiesKHR pSurfaceCaps = nullptr;
    PFN_vkGetPhysicalDeviceSurfaceFormatsKHR pSurfaceFormats = nullptr;
    PFN_vkCreateSwapchainKHR pCreateSwapchain = nullptr;
    PFN_vkDestroySwapchainKHR pDestroySwapchain = nullptr;
    PFN_vkGetSwapchainImagesKHR pGetSwapchainImages = nullptr;
    PFN_vkAcquireNextImageKHR pAcquireNextImage = nullptr;
    PFN_vkQueuePresentKHR pQueuePresent = nullptr;
    PFN_vkGetAndroidHardwareBufferPropertiesANDROID pGetAhbProps = nullptr;

    VkSurfaceKHR surface = VK_NULL_HANDLE;
    VkSwapchainKHR swapchain = VK_NULL_HANDLE;
    VkFormat swapFormat = VK_FORMAT_R8G8B8A8_UNORM;
    VkExtent2D swapExtent{};
    VkSurfaceTransformFlagBitsKHR swapTransform = VK_SURFACE_TRANSFORM_IDENTITY_BIT_KHR;
    VkSurfaceTransformFlagBitsKHR currentTransform = VK_SURFACE_TRANSFORM_IDENTITY_BIT_KHR;
    std::atomic<uint32_t> lastAhbW{0}, lastAhbH{0};
    std::vector<VkImage> swapImages;
    std::vector<VkSemaphore> renderSems;
    VkSemaphore acquireSem = VK_NULL_HANDLE;
    bool swapOutOfDate = false;

    ANativeWindow *curWin = nullptr;
    uint32_t curW = 0, curH = 0;
    uint64_t curGen = 0;
    ANativeWindow *pendingWin = nullptr;
    uint32_t pendingW = 0, pendingH = 0;
    uint64_t pendingGen = 0;

    FxRtApiVk api{};
    FxRtStreamVk *stream = nullptr;
    FxRtCaps caps{};
    std::array<FrameSlot, kMaxSlots> slots{};

    uint32_t width = 0, height = 0, multiplier = 2;
    bool performance = false;
    bool halfFlow = false;
    bool wideMotion = false;
    bool gpuTiming = false;
    bool initialized = false;
    bool bypass = false;
    bool antiArtifacts = false;
    int64_t vsyncPeriodNs = 0;
    int targetFpsCap = 0;
    float emaAlpha = 0.125f;
    float outlierRatio = 4.0f;
    float vsyncSlackMs = 2.0f;
    int queueDepth = 4;
    bool shizukuTiming = false;

    uint64_t frameId = 0;
    uint64_t fxTimestamp = 0;
    bool haveSourceTs = false;
    int64_t lastSourceTs = 0;

    std::atomic<uint64_t> generatedCount{0};
    std::atomic<uint64_t> postedCount{0};
    std::atomic<uint64_t> uniqueCount{0};
    std::atomic<uint64_t> captureCount{0};

    std::mutex statMu;
    std::string diag = "FXFG idle";
    double latencyMs = 0.0;
    double queueMs = 0.0;
    double flowMs = 0.0;
    double fusionMs = 0.0;
    int64_t statWindowStartNs = 0;
    double windowQueueSumMs = 0.0;
    double windowLatencySumMs = 0.0;
    uint64_t windowFrames = 0;
    std::deque<int64_t> postTimes;

    std::mutex queueMu;
    std::mutex hashMu;
    uint64_t lastCaptureHash = 0;
    bool haveCaptureHash = false;
    std::atomic<uint64_t> dedupLockFailures{0};

    std::thread worker;
    std::mutex mu;
    std::condition_variable cv;
    bool stop = false;
    bool hasPending = false;
    Frame pending{};

    std::thread presenter;
    std::mutex presentMu;
    std::condition_variable presentCv;
    std::deque<int> presentQueue;
    bool presentStop = false;

    void setDiag(const std::string &s) {
        std::lock_guard<std::mutex> lk(statMu);
        setCrashDiag(s);
        diag = s;
    }

    std::string getDiag() {
        std::lock_guard<std::mutex> lk(statMu);
        return diag;
    }
};

Renderer g;

bool hasExtension(const std::vector<VkExtensionProperties> &list, const char *name) {
    for (const auto &e : list) {
        if (std::strcmp(e.extensionName, name) == 0) return true;
    }
    return false;
}

uint32_t findMemoryType(uint32_t bits, VkMemoryPropertyFlags want) {
    VkPhysicalDeviceMemoryProperties props{};
    vkGetPhysicalDeviceMemoryProperties(g.gpu, &props);
    for (uint32_t i = 0; i < props.memoryTypeCount; ++i) {
        if ((bits & (1u << i)) && (props.memoryTypes[i].propertyFlags & want) == want) return i;
    }
    for (uint32_t i = 0; i < props.memoryTypeCount; ++i) {
        if (bits & (1u << i)) return i;
    }
    return UINT32_MAX;
}

void barrier(VkCommandBuffer cmd, VkImage image, VkImageLayout oldLayout, VkImageLayout newLayout,
             VkAccessFlags srcAccess, VkAccessFlags dstAccess, VkPipelineStageFlags srcStage,
             VkPipelineStageFlags dstStage, uint32_t srcQueue = VK_QUEUE_FAMILY_IGNORED,
             uint32_t dstQueue = VK_QUEUE_FAMILY_IGNORED) {
    VkImageMemoryBarrier b{VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER};
    b.srcAccessMask = srcAccess;
    b.dstAccessMask = dstAccess;
    b.oldLayout = oldLayout;
    b.newLayout = newLayout;
    b.srcQueueFamilyIndex = srcQueue;
    b.dstQueueFamilyIndex = dstQueue;
    b.image = image;
    b.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
    vkCmdPipelineBarrier(cmd, srcStage, dstStage, 0, 0, nullptr, 0, nullptr, 1, &b);
}

bool waitFence(VkFence fence, uint64_t timeoutNs = 5'000'000'000ULL) {
    VkResult rc = vkWaitForFences(g.device, 1, &fence, VK_TRUE, timeoutNs);
    if (rc != VK_SUCCESS) {
        LOGE("vkWaitForFences failed rc=%d", (int)rc);
        return false;
    }
    return true;
}

bool makeImage(VkFormat format, uint32_t w, uint32_t h, VkImageUsageFlags usage,
               VkImage &image, VkDeviceMemory &memory) {
    VkImageCreateInfo ci{VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO};
    ci.imageType = VK_IMAGE_TYPE_2D;
    ci.format = format;
    ci.extent = {w, h, 1};
    ci.mipLevels = 1;
    ci.arrayLayers = 1;
    ci.samples = VK_SAMPLE_COUNT_1_BIT;
    ci.tiling = VK_IMAGE_TILING_OPTIMAL;
    ci.usage = usage;
    ci.sharingMode = VK_SHARING_MODE_EXCLUSIVE;
    ci.initialLayout = VK_IMAGE_LAYOUT_UNDEFINED;
    VkResult rc = vkCreateImage(g.device, &ci, nullptr, &image);
    if (rc != VK_SUCCESS) {
        LOGE("vkCreateImage failed rc=%d", (int)rc);
        return false;
    }
    VkMemoryRequirements req{};
    vkGetImageMemoryRequirements(g.device, image, &req);
    uint32_t type = findMemoryType(req.memoryTypeBits, VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
    if (type == UINT32_MAX) {
        LOGE("no memory type for image");
        vkDestroyImage(g.device, image, nullptr);
        image = VK_NULL_HANDLE;
        return false;
    }
    VkMemoryAllocateInfo ai{VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO};
    ai.allocationSize = req.size;
    ai.memoryTypeIndex = type;
    rc = vkAllocateMemory(g.device, &ai, nullptr, &memory);
    if (rc != VK_SUCCESS) {
        LOGE("vkAllocateMemory(image) failed rc=%d", (int)rc);
        vkDestroyImage(g.device, image, nullptr);
        image = VK_NULL_HANDLE;
        return false;
    }
    rc = vkBindImageMemory(g.device, image, memory, 0);
    if (rc != VK_SUCCESS) {
        LOGE("vkBindImageMemory failed rc=%d", (int)rc);
        vkFreeMemory(g.device, memory, nullptr);
        vkDestroyImage(g.device, image, nullptr);
        image = VK_NULL_HANDLE;
        memory = VK_NULL_HANDLE;
        return false;
    }
    return true;
}

void destroySwapchain() {
    if (!g.device) return;
    {
        std::lock_guard<std::mutex> qlk(g.queueMu);
        vkDeviceWaitIdle(g.device);
    }
    for (auto s : g.renderSems) {
        if (s) vkDestroySemaphore(g.device, s, nullptr);
    }
    g.renderSems.clear();
    if (g.acquireSem) {
        vkDestroySemaphore(g.device, g.acquireSem, nullptr);
        g.acquireSem = VK_NULL_HANDLE;
    }
    if (g.swapchain) {
        g.pDestroySwapchain(g.device, g.swapchain, nullptr);
        g.swapchain = VK_NULL_HANDLE;
    }
    if (g.surface) {
        g.pDestroySurface(g.instance, g.surface, nullptr);
        g.surface = VK_NULL_HANDLE;
    }
    g.swapImages.clear();
    g.swapOutOfDate = false;
}

void destroyVulkanObjects() {
    destroySwapchain();
    if (g.device) {
        vkDeviceWaitIdle(g.device);
        for (auto &slot : g.slots) {
            for (uint32_t i = 0; i < kMaxOutputs; ++i) {
                if (slot.outputs[i]) vkDestroyImage(g.device, slot.outputs[i], nullptr);
                if (slot.outputMems[i]) vkFreeMemory(g.device, slot.outputMems[i], nullptr);
            }
            if (slot.inputCopy) vkDestroyImage(g.device, slot.inputCopy, nullptr);
            if (slot.inputCopyMem) vkFreeMemory(g.device, slot.inputCopyMem, nullptr);
            slot = {};
        }
        if (g.cmdA) vkFreeCommandBuffers(g.device, g.commandPool, 1, &g.cmdA);
        if (g.cmdB) vkFreeCommandBuffers(g.device, g.commandPool, 1, &g.cmdB);
        g.cmdA = g.cmdB = VK_NULL_HANDLE;
        if (g.fenceA) vkDestroyFence(g.device, g.fenceA, nullptr);
        if (g.fenceB) vkDestroyFence(g.device, g.fenceB, nullptr);
        g.fenceA = g.fenceB = VK_NULL_HANDLE;
        if (g.commandPool) vkDestroyCommandPool(g.device, g.commandPool, nullptr);
        g.commandPool = VK_NULL_HANDLE;
        vkDestroyDevice(g.device, nullptr);
        g.device = VK_NULL_HANDLE;
    }
    if (g.instance) {
        vkDestroyInstance(g.instance, nullptr);
        g.instance = VK_NULL_HANDLE;
    }
    g.gpu = VK_NULL_HANDLE;
    g.queue = VK_NULL_HANDLE;
    g.queueFamily = UINT32_MAX;
}

bool createInstanceAndDevice() {
    uint32_t instCount = 0;
    vkEnumerateInstanceExtensionProperties(nullptr, &instCount, nullptr);
    std::vector<VkExtensionProperties> instExt(instCount);
    vkEnumerateInstanceExtensionProperties(nullptr, &instCount, instExt.data());
    std::vector<const char *> enabled;
    for (const char *name : {VK_KHR_SURFACE_EXTENSION_NAME, VK_KHR_ANDROID_SURFACE_EXTENSION_NAME}) {
        if (hasExtension(instExt, name)) enabled.push_back(name);
        else LOGE("missing instance extension %s", name);
    }
    if (enabled.size() < 2) return false;

    VkApplicationInfo app{VK_STRUCTURE_TYPE_APPLICATION_INFO};
    app.pApplicationName = "FXFG MPV Player";
    app.applicationVersion = 1;
    app.pEngineName = "Frayxel";
    app.engineVersion = 1;
    app.apiVersion = VK_API_VERSION_1_1;

    VkInstanceCreateInfo ici{VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO};
    ici.pApplicationInfo = &app;
    ici.enabledExtensionCount = (uint32_t)enabled.size();
    ici.ppEnabledExtensionNames = enabled.data();
    VkResult rc = vkCreateInstance(&ici, nullptr, &g.instance);
    if (rc != VK_SUCCESS) {
        LOGE("vkCreateInstance failed rc=%d", (int)rc);
        return false;
    }

    g.pCreateAndroidSurface = (PFN_vkCreateAndroidSurfaceKHR)vkGetInstanceProcAddr(g.instance, "vkCreateAndroidSurfaceKHR");
    g.pDestroySurface = (PFN_vkDestroySurfaceKHR)vkGetInstanceProcAddr(g.instance, "vkDestroySurfaceKHR");
    g.pSurfaceSupport = (PFN_vkGetPhysicalDeviceSurfaceSupportKHR)vkGetInstanceProcAddr(g.instance, "vkGetPhysicalDeviceSurfaceSupportKHR");
    g.pSurfaceCaps = (PFN_vkGetPhysicalDeviceSurfaceCapabilitiesKHR)vkGetInstanceProcAddr(g.instance, "vkGetPhysicalDeviceSurfaceCapabilitiesKHR");
    g.pSurfaceFormats = (PFN_vkGetPhysicalDeviceSurfaceFormatsKHR)vkGetInstanceProcAddr(g.instance, "vkGetPhysicalDeviceSurfaceFormatsKHR");
    g.pCreateSwapchain = (PFN_vkCreateSwapchainKHR)vkGetInstanceProcAddr(g.instance, "vkCreateSwapchainKHR");
    g.pDestroySwapchain = (PFN_vkDestroySwapchainKHR)vkGetInstanceProcAddr(g.instance, "vkDestroySwapchainKHR");
    g.pGetSwapchainImages = (PFN_vkGetSwapchainImagesKHR)vkGetInstanceProcAddr(g.instance, "vkGetSwapchainImagesKHR");
    g.pAcquireNextImage = (PFN_vkAcquireNextImageKHR)vkGetInstanceProcAddr(g.instance, "vkAcquireNextImageKHR");
    g.pQueuePresent = (PFN_vkQueuePresentKHR)vkGetInstanceProcAddr(g.instance, "vkQueuePresentKHR");
    if (!g.pCreateAndroidSurface || !g.pDestroySurface || !g.pSurfaceSupport || !g.pSurfaceCaps ||
        !g.pSurfaceFormats || !g.pCreateSwapchain || !g.pDestroySwapchain || !g.pGetSwapchainImages ||
        !g.pAcquireNextImage || !g.pQueuePresent) {
        LOGE("failed to resolve surface/swapchain entry points");
        return false;
    }

    uint32_t devCount = 0;
    vkEnumeratePhysicalDevices(g.instance, &devCount, nullptr);
    if (devCount == 0) return false;
    std::vector<VkPhysicalDevice> devs(devCount);
    vkEnumeratePhysicalDevices(g.instance, &devCount, devs.data());

    for (VkPhysicalDevice pd : devs) {
        uint32_t extCount = 0;
        vkEnumerateDeviceExtensionProperties(pd, nullptr, &extCount, nullptr);
        std::vector<VkExtensionProperties> exts(extCount);
        vkEnumerateDeviceExtensionProperties(pd, nullptr, &extCount, exts.data());
        if (!hasExtension(exts, VK_KHR_SWAPCHAIN_EXTENSION_NAME) ||
            !hasExtension(exts, VK_ANDROID_EXTERNAL_MEMORY_ANDROID_HARDWARE_BUFFER_EXTENSION_NAME))
            continue;
        VkPhysicalDeviceProperties props{};
        vkGetPhysicalDeviceProperties(pd, &props);
        if (props.apiVersion < VK_API_VERSION_1_1) continue;
        VkPhysicalDeviceFeatures feat{};
        vkGetPhysicalDeviceFeatures(pd, &feat);
        if (!feat.shaderStorageImageWriteWithoutFormat) continue;

        uint32_t qCount = 0;
        vkGetPhysicalDeviceQueueFamilyProperties(pd, &qCount, nullptr);
        std::vector<VkQueueFamilyProperties> qs(qCount);
        vkGetPhysicalDeviceQueueFamilyProperties(pd, &qCount, qs.data());
        uint32_t chosen = UINT32_MAX;
        for (uint32_t i = 0; i < qCount; ++i) {
            auto flags = qs[i].queueFlags;
            if ((flags & VK_QUEUE_GRAPHICS_BIT) && (flags & VK_QUEUE_COMPUTE_BIT)) {
                chosen = i;
                break;
            }
        }
        if (chosen == UINT32_MAX) continue;
        for (uint32_t i = 0; i < qCount; ++i) {
            if ((qs[i].queueFlags & VK_QUEUE_COMPUTE_BIT) && chosen == UINT32_MAX) chosen = i;
        }
        g.gpu = pd;
        g.queueFamily = chosen;
        std::vector<const char *> devExt;
        devExt.push_back(VK_KHR_SWAPCHAIN_EXTENSION_NAME);
        devExt.push_back(VK_ANDROID_EXTERNAL_MEMORY_ANDROID_HARDWARE_BUFFER_EXTENSION_NAME);
        if (hasExtension(exts, VK_KHR_EXTERNAL_MEMORY_EXTENSION_NAME))
            devExt.push_back(VK_KHR_EXTERNAL_MEMORY_EXTENSION_NAME);
        VkPhysicalDeviceFeatures enable{};
        enable.shaderStorageImageWriteWithoutFormat = VK_TRUE;
        VkDeviceCreateInfo dci{VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO};
        float priority = 1.0f;
        VkDeviceQueueCreateInfo qci{VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO};
        qci.queueFamilyIndex = chosen;
        qci.queueCount = 1;
        qci.pQueuePriorities = &priority;
        dci.queueCreateInfoCount = 1;
        dci.pQueueCreateInfos = &qci;
        dci.enabledExtensionCount = (uint32_t)devExt.size();
        dci.ppEnabledExtensionNames = devExt.data();
        dci.pEnabledFeatures = &enable;
        rc = vkCreateDevice(pd, &dci, nullptr, &g.device);
        if (rc != VK_SUCCESS) {
            LOGE("vkCreateDevice failed rc=%d", (int)rc);
            g.gpu = VK_NULL_HANDLE;
            continue;
        }
        vkGetDeviceQueue(g.device, chosen, 0, &g.queue);
        g.pGetAhbProps = (PFN_vkGetAndroidHardwareBufferPropertiesANDROID)vkGetDeviceProcAddr(
            g.device, "vkGetAndroidHardwareBufferPropertiesANDROID");
        if (!g.pGetAhbProps)
            g.pGetAhbProps = (PFN_vkGetAndroidHardwareBufferPropertiesANDROID)vkGetInstanceProcAddr(
                g.instance, "vkGetAndroidHardwareBufferPropertiesANDROID");
        LOGI("GPU=%s api=%u.%u family=%u ahbProps=%p", props.deviceName,
             VK_VERSION_MAJOR(props.apiVersion), VK_VERSION_MINOR(props.apiVersion), chosen,
             (void *)g.pGetAhbProps);
        break;
    }
    if (!g.device) {
        LOGE("no suitable Vulkan device");
        return false;
    }

    VkCommandPoolCreateInfo cpci{VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO};
    cpci.flags = VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT;
    cpci.queueFamilyIndex = g.queueFamily;
    rc = vkCreateCommandPool(g.device, &cpci, nullptr, &g.commandPool);
    if (rc != VK_SUCCESS) return false;
    VkCommandBufferAllocateInfo cbai{VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO};
    cbai.commandPool = g.commandPool;
    cbai.level = VK_COMMAND_BUFFER_LEVEL_PRIMARY;
    cbai.commandBufferCount = 1;
    if (vkAllocateCommandBuffers(g.device, &cbai, &g.cmdA) != VK_SUCCESS) return false;
    if (vkAllocateCommandBuffers(g.device, &cbai, &g.cmdB) != VK_SUCCESS) return false;
    VkFenceCreateInfo fci{VK_STRUCTURE_TYPE_FENCE_CREATE_INFO};
    fci.flags = VK_FENCE_CREATE_SIGNALED_BIT;
    if (vkCreateFence(g.device, &fci, nullptr, &g.fenceA) != VK_SUCCESS) return false;
    if (vkCreateFence(g.device, &fci, nullptr, &g.fenceB) != VK_SUCCESS) return false;
    return true;
}

bool createFrayxel() {
    g.api = {};
    g.api.structSize = sizeof(g.api);
    int32_t rc = fxGetRealtimeApiVulkan(FXRT_ABI_V2, &g.api);
    if (rc != FXRT_OK || !g.api.getCaps || !g.api.create || !g.api.record ||
        !g.api.submitted || !g.api.retire || !g.api.destroy || !g.api.queryFormat) {
        LOGE("fxGetRealtimeApiVulkan failed rc=%d", (int)rc);
        return false;
    }
    g.caps = {};
    g.caps.structSize = sizeof(g.caps);
    rc = g.api.getCaps(g.gpu, g.device, g.queueFamily, &g.caps);
    if (rc != FXRT_OK || !(g.caps.flags & FXRT_CAP_FLOW)) {
        LOGE("Frayxel caps unsupported rc=%d flags=0x%x", (int)rc, g.caps.flags);
        return false;
    }
    FxRtConfig cfg{};
    cfg.structSize = sizeof(cfg);
    cfg.algorithm = FXRT_FLOW;
    cfg.shaderVariant = g.performance ? FXRT_PERFORMANCE : FXRT_STANDARD;
    if (g.halfFlow) cfg.options |= FXRT_HALF_FLOW;
    if (g.wideMotion) cfg.options |= FXRT_WIDE_MOTION;
    if (g.gpuTiming) cfg.options |= FXRT_TIMING;
    cfg.lumaMode = 0;
    rc = g.api.create(g.gpu, g.device, g.queueFamily, &cfg, 0, &g.stream);
    if (rc != FXRT_OK || !g.stream) {
        LOGE("Frayxel create failed rc=%d err=%s", (int)rc,
             g.api.lastError ? g.api.lastError() : "");
        g.stream = nullptr;
        return false;
    }
    uint32_t flags = 0;
    rc = g.api.queryFormat(g.stream, VK_FORMAT_R8G8B8A8_UNORM, &flags);
    if (rc != FXRT_OK || (flags & (FX_FORMAT_INPUT | FX_FORMAT_OUTPUT)) !=
                             (FX_FORMAT_INPUT | FX_FORMAT_OUTPUT)) {
        LOGE("Frayxel format unsupported rc=%d flags=0x%x", (int)rc, flags);
        g.api.destroy(g.stream);
        g.stream = nullptr;
        return false;
    }
    LOGI("Frayxel stream created caps=0x%x maxMult=%u variant=%s%s%s%s", g.caps.flags,
         g.caps.maxFlowMultiplier, g.performance ? "perf" : "std",
         g.halfFlow ? "+half" : "", g.wideMotion ? "+wide" : "",
         g.gpuTiming ? "+timing" : "");
    return true;
}

bool createImages() {
    for (auto &slot : g.slots) {
        slot = {};
        if (!makeImage(VK_FORMAT_R8G8B8A8_UNORM, g.width, g.height,
                       VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT |
                           VK_IMAGE_USAGE_TRANSFER_SRC_BIT,
                       slot.inputCopy, slot.inputCopyMem)) {
            return false;
        }
        for (uint32_t i = 0; i + 1 < g.multiplier && i < kMaxOutputs; ++i) {
            if (!makeImage(VK_FORMAT_R8G8B8A8_UNORM, g.width, g.height,
                           VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT,
                           slot.outputs[i], slot.outputMems[i])) {
                return false;
            }
        }
        slot.outputsInit = false;
    }
    return true;
}

bool createSwapchain() {
    destroySwapchain();
    if (!g.curWin || !g.instance || !g.device) return false;
    VkAndroidSurfaceCreateInfoKHR sci{VK_STRUCTURE_TYPE_ANDROID_SURFACE_CREATE_INFO_KHR};
    sci.window = g.curWin;
    VkResult rc = g.pCreateAndroidSurface(g.instance, &sci, nullptr, &g.surface);
    if (rc != VK_SUCCESS) {
        LOGE("vkCreateAndroidSurfaceKHR failed rc=%d", (int)rc);
        return false;
    }
    VkBool32 present = VK_FALSE;
    rc = g.pSurfaceSupport(g.gpu, g.queueFamily, g.surface, &present);
    if (rc != VK_SUCCESS || !present) {
        LOGE("queue family %u cannot present rc=%d present=%d", g.queueFamily, (int)rc, (int)present);
        destroySwapchain();
        return false;
    }
    VkSurfaceCapabilitiesKHR caps{};
    g.pSurfaceCaps(g.gpu, g.surface, &caps);
    uint32_t fmtCount = 0;
    g.pSurfaceFormats(g.gpu, g.surface, &fmtCount, nullptr);
    std::vector<VkSurfaceFormatKHR> fmts(fmtCount);
    if (fmtCount) g.pSurfaceFormats(g.gpu, g.surface, &fmtCount, fmts.data());
    VkSurfaceFormatKHR chosen{VK_FORMAT_R8G8B8A8_UNORM, VK_COLOR_SPACE_SRGB_NONLINEAR_KHR};
    bool found = false;
    for (const auto &f : fmts) {
        if (f.format == VK_FORMAT_R8G8B8A8_UNORM) {
            chosen = f;
            found = true;
            break;
        }
    }
    if (!found) {
        for (const auto &f : fmts) {
            if (f.format == VK_FORMAT_R8G8B8A8_SRGB) {
                chosen = f;
                found = true;
                break;
            }
        }
    }
    if (!found && !fmts.empty()) chosen = fmts.front();
    uint32_t imageCount = caps.minImageCount + 1;
    if (caps.maxImageCount && imageCount > caps.maxImageCount) imageCount = caps.maxImageCount;
    if (imageCount < 2) imageCount = 2;
    VkExtent2D extent = caps.currentExtent;
    if (extent.width == 0 || extent.width == UINT32_MAX) extent.width = g.curW ? g.curW : 1920;
    if (extent.height == 0 || extent.height == UINT32_MAX) extent.height = g.curH ? g.curH : 1080;
    if (!(caps.supportedUsageFlags & VK_IMAGE_USAGE_TRANSFER_DST_BIT)) {
        LOGE("surface lacks TRANSFER_DST");
        destroySwapchain();
        return false;
    }
    VkSwapchainCreateInfoKHR swci{VK_STRUCTURE_TYPE_SWAPCHAIN_CREATE_INFO_KHR};
    swci.surface = g.surface;
    swci.minImageCount = imageCount;
    swci.imageFormat = chosen.format;
    swci.imageColorSpace = chosen.colorSpace;
    swci.imageExtent = extent;
    swci.imageArrayLayers = 1;
    swci.imageUsage = VK_IMAGE_USAGE_TRANSFER_DST_BIT;
    swci.imageSharingMode = VK_SHARING_MODE_EXCLUSIVE;
    // The swapchain image is already rendered in the SurfaceView's logical
    // orientation (e.g. 2608x1200 in landscape). Tell Android no pre-rotation
    // was applied and let the compositor handle the panel transform. Using
    // caps.currentTransform here makes SurfaceFlinger skip its rotation while
    // our content is not pre-rotated, so the picture appears rotated 90°.
    swci.preTransform = VK_SURFACE_TRANSFORM_IDENTITY_BIT_KHR;
    if (!(caps.supportedTransforms & swci.preTransform)) {
        swci.preTransform = caps.currentTransform;
    }
    swci.compositeAlpha = VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR;
    swci.presentMode = VK_PRESENT_MODE_FIFO_KHR;
    swci.clipped = VK_TRUE;
    rc = g.pCreateSwapchain(g.device, &swci, nullptr, &g.swapchain);
    if (rc != VK_SUCCESS) {
        LOGE("vkCreateSwapchainKHR failed rc=%d", (int)rc);
        destroySwapchain();
        return false;
    }
    uint32_t realCount = 0;
    g.pGetSwapchainImages(g.device, g.swapchain, &realCount, nullptr);
    g.swapImages.resize(realCount);
    g.pGetSwapchainImages(g.device, g.swapchain, &realCount, g.swapImages.data());
    VkSemaphoreCreateInfo semci{VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO};
    if (vkCreateSemaphore(g.device, &semci, nullptr, &g.acquireSem) != VK_SUCCESS) {
        destroySwapchain();
        return false;
    }
    g.renderSems.resize(realCount, VK_NULL_HANDLE);
    for (auto &s : g.renderSems) {
        if (vkCreateSemaphore(g.device, &semci, nullptr, &s) != VK_SUCCESS) {
            destroySwapchain();
            return false;
        }
    }
    g.swapExtent = extent;
    g.swapFormat = chosen.format;
    g.swapTransform = swci.preTransform;
    g.currentTransform = caps.currentTransform;
    g.swapOutOfDate = false;
    {
        char buf[256];
        snprintf(buf, sizeof(buf), "swapchain=%ux%u fmt=%d images=%u", extent.width,
                 extent.height, (int)chosen.format, realCount);
        LOGI("%s", buf);
    }
    return true;
}

void applyPendingSurfaceIfNeeded() {
    ANativeWindow *newWin = nullptr;
    uint32_t newW = 0, newH = 0;
    uint64_t newGen = 0;
    {
        std::lock_guard<std::mutex> lk(g.mu);
        if (g.pendingGen == g.curGen) return;
        newGen = g.pendingGen;
        newWin = g.pendingWin;
        newW = g.pendingW;
        newH = g.pendingH;
        g.pendingWin = nullptr;
        g.pendingW = g.pendingH = 0;
    }
    destroySwapchain();
    if (g.curWin) {
        ANativeWindow_release(g.curWin);
        g.curWin = nullptr;
    }
    g.curWin = newWin;
    g.curW = newW;
    g.curH = newH;
    g.curGen = newGen;
    if (g.curWin) {
        if (!createSwapchain()) {
            ANativeWindow_release(g.curWin);
            g.curWin = nullptr;
        }
    }
    if (g.curWin) {
        char buf[128];
        snprintf(buf, sizeof(buf), "surface=%p %ux%u", (void *)g.curWin, g.curW, g.curH);
        LOGI("%s", buf);
    }
}

bool importAhb(AHardwareBuffer *ahb, ImportedAhb &out) {
    out = {};
    if (!ahb || !g.pGetAhbProps) return false;
    AHardwareBuffer_Desc desc{};
    AHardwareBuffer_describe(ahb, &desc);
    VkAndroidHardwareBufferPropertiesANDROID props{};
    props.sType = VK_STRUCTURE_TYPE_ANDROID_HARDWARE_BUFFER_PROPERTIES_ANDROID;
    VkAndroidHardwareBufferFormatPropertiesANDROID fmtProps{};
    fmtProps.sType = VK_STRUCTURE_TYPE_ANDROID_HARDWARE_BUFFER_FORMAT_PROPERTIES_ANDROID;
    props.pNext = &fmtProps;
    VkResult rc = g.pGetAhbProps(g.device, ahb, &props);
    if (rc != VK_SUCCESS) {
        LOGE("vkGetAndroidHardwareBufferPropertiesANDROID failed rc=%d", (int)rc);
        return false;
    }
    VkFormat fmt = fmtProps.format;
    if (fmt == VK_FORMAT_UNDEFINED) {
        switch (desc.format) {
            case AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM:
            case AHARDWAREBUFFER_FORMAT_R8G8B8X8_UNORM:
                fmt = VK_FORMAT_R8G8B8A8_UNORM;
                break;
            case AHARDWAREBUFFER_FORMAT_R8G8B8_UNORM:
                fmt = VK_FORMAT_R8G8B8_UNORM;
                break;
            default:
                LOGE("unsupported AHB format desc=%u vk=%d", desc.format, (int)fmt);
                return false;
        }
    }
    if (fmt != VK_FORMAT_R8G8B8A8_UNORM && fmt != VK_FORMAT_R8G8B8A8_SRGB) {
        LOGE("unexpected imported AHB vk format=%d desc=%u", (int)fmt, desc.format);
        return false;
    }
    VkExternalMemoryImageCreateInfo ext{VK_STRUCTURE_TYPE_EXTERNAL_MEMORY_IMAGE_CREATE_INFO};
    ext.handleTypes = VK_EXTERNAL_MEMORY_HANDLE_TYPE_ANDROID_HARDWARE_BUFFER_BIT_ANDROID;
    VkImageCreateInfo ci{VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO};
    ci.pNext = &ext;
    ci.imageType = VK_IMAGE_TYPE_2D;
    ci.format = fmt;
    ci.extent = {desc.width, desc.height, 1};
    ci.mipLevels = 1;
    ci.arrayLayers = 1;
    ci.samples = VK_SAMPLE_COUNT_1_BIT;
    ci.tiling = VK_IMAGE_TILING_OPTIMAL;
    ci.usage = VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT;
    ci.sharingMode = VK_SHARING_MODE_EXCLUSIVE;
    ci.initialLayout = VK_IMAGE_LAYOUT_UNDEFINED;
    rc = vkCreateImage(g.device, &ci, nullptr, &out.image);
    if (rc != VK_SUCCESS) {
        LOGE("vkCreateImage(AHB) failed rc=%d fmt=%d %ux%u", (int)rc, (int)fmt, desc.width, desc.height);
        out = {};
        return false;
    }
    VkMemoryDedicatedAllocateInfo dedicated{VK_STRUCTURE_TYPE_MEMORY_DEDICATED_ALLOCATE_INFO};
    dedicated.image = out.image;
    VkImportAndroidHardwareBufferInfoANDROID import{
        VK_STRUCTURE_TYPE_IMPORT_ANDROID_HARDWARE_BUFFER_INFO_ANDROID};
    import.pNext = &dedicated;
    import.buffer = ahb;
    uint32_t type = findMemoryType(props.memoryTypeBits, VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
    if (type == UINT32_MAX) {
        LOGE("no memory type for AHB bits=0x%x", props.memoryTypeBits);
        vkDestroyImage(g.device, out.image, nullptr);
        out = {};
        return false;
    }
    VkMemoryAllocateInfo ai{VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO};
    ai.pNext = &import;
    ai.allocationSize = props.allocationSize;
    ai.memoryTypeIndex = type;
    rc = vkAllocateMemory(g.device, &ai, nullptr, &out.memory);
    if (rc != VK_SUCCESS) {
        LOGE("vkAllocateMemory(AHB) failed rc=%d", (int)rc);
        vkDestroyImage(g.device, out.image, nullptr);
        out = {};
        return false;
    }
    rc = vkBindImageMemory(g.device, out.image, out.memory, 0);
    if (rc != VK_SUCCESS) {
        LOGE("vkBindImageMemory(AHB) failed rc=%d", (int)rc);
        vkFreeMemory(g.device, out.memory, nullptr);
        vkDestroyImage(g.device, out.image, nullptr);
        out = {};
        return false;
    }
    out.format = fmt;
    out.width = desc.width;
    out.height = desc.height;
    g.lastAhbW = desc.width;
    g.lastAhbH = desc.height;
    return true;
}

void destroyImported(ImportedAhb &imp) {
    if (imp.memory) vkFreeMemory(g.device, imp.memory, nullptr);
    if (imp.image) vkDestroyImage(g.device, imp.image, nullptr);
    imp = {};
}

bool presentImage(VkImage src, bool srcIsOutput) {
    if (g.swapchain == VK_NULL_HANDLE || g.swapOutOfDate) {
        if (g.swapOutOfDate) {
            destroySwapchain();
            if (!createSwapchain()) return false;
        } else if (!createSwapchain()) {
            return false;
        }
    }
    if (g.swapchain == VK_NULL_HANDLE || g.swapImages.empty()) return false;
    uint32_t idx = 0;
    VkResult ar = g.pAcquireNextImage(g.device, g.swapchain, 500'000'000ULL, g.acquireSem,
                                      VK_NULL_HANDLE, &idx);
    if (ar == VK_ERROR_OUT_OF_DATE_KHR) {
        destroySwapchain();
        if (!createSwapchain()) return false;
        ar = g.pAcquireNextImage(g.device, g.swapchain, 500'000'000ULL, g.acquireSem,
                                 VK_NULL_HANDLE, &idx);
    }
    if (ar != VK_SUCCESS && ar != VK_SUBOPTIMAL_KHR) {
        LOGW("vkAcquireNextImageKHR rc=%d", (int)ar);
        if (ar == VK_ERROR_OUT_OF_DATE_KHR) g.swapOutOfDate = true;
        return false;
    }
    if (idx >= g.swapImages.size()) return false;

    vkResetCommandBuffer(g.cmdB, 0);
    VkCommandBufferBeginInfo bi{VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO};
    bi.flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
    if (vkBeginCommandBuffer(g.cmdB, &bi) != VK_SUCCESS) return false;

    VkImageLayout oldLayout = srcIsOutput ? VK_IMAGE_LAYOUT_GENERAL
                                          : VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
    VkAccessFlags srcAccess = srcIsOutput ? VK_ACCESS_SHADER_WRITE_BIT
                                          : VK_ACCESS_SHADER_READ_BIT;
    barrier(g.cmdB, src, oldLayout, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, srcAccess,
            VK_ACCESS_TRANSFER_READ_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
            VK_PIPELINE_STAGE_TRANSFER_BIT);
    barrier(g.cmdB, g.swapImages[idx], VK_IMAGE_LAYOUT_UNDEFINED,
            VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, 0, VK_ACCESS_TRANSFER_WRITE_BIT,
            VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT);

    if (g.width == g.swapExtent.width && g.height == g.swapExtent.height) {
        VkImageCopy region{};
        region.srcSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1};
        region.dstSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1};
        region.extent = {g.width, g.height, 1};
        vkCmdCopyImage(g.cmdB, src, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, g.swapImages[idx],
                       VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, 1, &region);
    } else {
        VkImageBlit region{};
        region.srcSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1};
        region.srcOffsets[1] = {(int32_t)g.width, (int32_t)g.height, 1};
        region.dstSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1};
        region.dstOffsets[1] = {(int32_t)g.swapExtent.width, (int32_t)g.swapExtent.height, 1};
        vkCmdBlitImage(g.cmdB, src, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, g.swapImages[idx],
                       VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, 1, &region, VK_FILTER_LINEAR);
    }

    barrier(g.cmdB, src, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, oldLayout, VK_ACCESS_TRANSFER_READ_BIT,
            0, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT);
    barrier(g.cmdB, g.swapImages[idx], VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
            VK_IMAGE_LAYOUT_PRESENT_SRC_KHR, VK_ACCESS_TRANSFER_WRITE_BIT, 0,
            VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT);
    if (vkEndCommandBuffer(g.cmdB) != VK_SUCCESS) return false;

    VkPipelineStageFlags waitStage = VK_PIPELINE_STAGE_TRANSFER_BIT;
    VkSubmitInfo si{VK_STRUCTURE_TYPE_SUBMIT_INFO};
    si.waitSemaphoreCount = 1;
    si.pWaitSemaphores = &g.acquireSem;
    si.pWaitDstStageMask = &waitStage;
    si.commandBufferCount = 1;
    si.pCommandBuffers = &g.cmdB;
    si.signalSemaphoreCount = 1;
    si.pSignalSemaphores = &g.renderSems[idx];
    VkResult pr = VK_ERROR_UNKNOWN;
    {
        std::lock_guard<std::mutex> qlk(g.queueMu);
        vkResetFences(g.device, 1, &g.fenceB);
        if (vkQueueSubmit(g.queue, 1, &si, g.fenceB) != VK_SUCCESS) {
            LOGW("present submit failed");
            return false;
        }
        VkPresentInfoKHR pi{VK_STRUCTURE_TYPE_PRESENT_INFO_KHR};
        pi.waitSemaphoreCount = 1;
        pi.pWaitSemaphores = &g.renderSems[idx];
        pi.swapchainCount = 1;
        pi.pSwapchains = &g.swapchain;
        pi.pImageIndices = &idx;
        pr = g.pQueuePresent(g.queue, &pi);
    }
    if (pr == VK_ERROR_OUT_OF_DATE_KHR || pr == VK_SUBOPTIMAL_KHR) {
        g.swapOutOfDate = true;
    } else if (pr != VK_SUCCESS) {
        LOGW("vkQueuePresentKHR rc=%d", (int)pr);
    }
    bool waited = waitFence(g.fenceB);
    if (!waited) return false;
    if (pr == VK_SUCCESS || pr == VK_SUBOPTIMAL_KHR) {
        g.postedCount.fetch_add(1);
        auto now = std::chrono::steady_clock::now().time_since_epoch().count();
        {
            std::lock_guard<std::mutex> lk(g.statMu);
            g.postTimes.push_back((int64_t)now);
            if (g.postTimes.size() > 32) g.postTimes.pop_front();
        }
        return true;
    }
    return false;
}

void releaseFrame(Frame &f) {
    if (f.ahb) {
        AHardwareBuffer_release(f.ahb);
        f.ahb = nullptr;
    }
}

bool computeLumaHash(AHardwareBuffer *ahb, uint64_t &outHash) {
    AHardwareBuffer_Desc desc{};
    AHardwareBuffer_describe(ahb, &desc);
    if (desc.width == 0 || desc.height == 0 || desc.stride < desc.width) return false;
    if (desc.format != AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM &&
        desc.format != AHARDWAREBUFFER_FORMAT_R8G8B8X8_UNORM) {
        return false;
    }
    void *data = nullptr;
    if (AHardwareBuffer_lock(ahb, AHARDWAREBUFFER_USAGE_CPU_READ_OFTEN, -1, nullptr, &data) != 0 ||
        !data) {
        return false;
    }
    auto *base = static_cast<const uint8_t *>(data);
    const size_t strideBytes = (size_t)desc.stride * 4u;
    uint64_t hash = 1469598103934665603ULL;
    for (uint32_t gy = 0; gy < 8; ++gy) {
        uint32_t y0 = (uint32_t)((uint64_t)gy * desc.height / 8u);
        uint32_t y1 = (uint32_t)((uint64_t)(gy + 1) * desc.height / 8u);
        if (y1 <= y0) y1 = std::min(desc.height, y0 + 1u);
        for (uint32_t gx = 0; gx < 8; ++gx) {
            uint32_t x0 = (uint32_t)((uint64_t)gx * desc.width / 8u);
            uint32_t x1 = (uint32_t)((uint64_t)(gx + 1) * desc.width / 8u);
            if (x1 <= x0) x1 = std::min(desc.width, x0 + 1u);
            uint32_t sum = 0;
            for (uint32_t sy = 0; sy < 2; ++sy) {
                uint32_t y = y0 + (y1 - y0) * (sy * 2u + 1u) / 4u;
                if (y >= desc.height) y = desc.height - 1u;
                const uint8_t *row = base + (size_t)y * strideBytes;
                for (uint32_t sx = 0; sx < 2; ++sx) {
                    uint32_t x = x0 + (x1 - x0) * (sx * 2u + 1u) / 4u;
                    if (x >= desc.width) x = desc.width - 1u;
                    const uint8_t *px = row + (size_t)x * 4u;
                    sum += ((uint32_t)px[0] * 77u + (uint32_t)px[1] * 150u +
                            (uint32_t)px[2] * 29u) >> 8;
                }
            }
            uint8_t cell = (uint8_t)std::min<uint32_t>(255u, sum / 4u);
            hash ^= cell;
            hash *= 1099511628211ULL;
        }
    }
    AHardwareBuffer_unlock(ahb, nullptr);
    outHash = hash;
    return true;
}

void recordFrameStats(double qMs, double lMs) {
    auto nowNs = (int64_t)std::chrono::duration_cast<std::chrono::nanoseconds>(
        std::chrono::steady_clock::now().time_since_epoch()).count();
    std::lock_guard<std::mutex> lk(g.statMu);
    if (g.statWindowStartNs == 0) g.statWindowStartNs = nowNs;
    g.windowQueueSumMs += qMs;
    g.windowLatencySumMs += lMs;
    g.windowFrames++;
    if (nowNs - g.statWindowStartNs >= 1'000'000'000LL && g.windowFrames > 0) {
        g.queueMs = g.windowQueueSumMs / (double)g.windowFrames;
        g.latencyMs = g.windowLatencySumMs / (double)g.windowFrames;
        g.windowQueueSumMs = 0.0;
        g.windowLatencySumMs = 0.0;
        g.windowFrames = 0;
        g.statWindowStartNs = nowNs;
    }
}

int acquireSlot() {
    std::unique_lock<std::mutex> lk(g.presentMu);
    int idx = -1;
    g.presentCv.wait(lk, [&] {
        if (g.presentStop) return true;
        for (int i = 0; i < kMaxSlots; ++i) {
            if (!g.slots[i].inUse) {
                idx = i;
                return true;
            }
        }
        return false;
    });
    if (g.presentStop || idx < 0) return -1;
    g.slots[idx].inUse = true;
    return idx;
}

void releaseSlot(int idx) {
    {
        std::lock_guard<std::mutex> lk(g.presentMu);
        if (idx >= 0 && idx < kMaxSlots) g.slots[idx].inUse = false;
    }
    g.presentCv.notify_all();
}

void enqueueSlot(int idx) {
    bool queued = false;
    {
        std::lock_guard<std::mutex> lk(g.presentMu);
        if (!g.presentStop) {
            g.presentQueue.push_back(idx);
            queued = true;
        } else if (idx >= 0 && idx < kMaxSlots) {
            g.slots[idx].inUse = false;
        }
    }
    g.presentCv.notify_all();
    (void)queued;
}

void updateRuntimeDiag() {
    char buf[384];
    snprintf(buf, sizeof(buf),
             "FXFG %ux%u mult=%u mode=%s%s%s%s stream=%p swap=%ux%u fmt=%d xf=%u curxf=%u ahb=%ux%u generated=%llu posted=%llu unique=%llu dedupFail=%llu",
             g.width, g.height, g.multiplier, g.performance ? "perf" : "std",
             g.halfFlow ? "+half" : "", g.wideMotion ? "+wide" : "",
             g.gpuTiming ? "+timing" : "",
             (void *)g.stream, g.swapExtent.width, g.swapExtent.height, (int)g.swapFormat,
             (unsigned)g.swapTransform, (unsigned)g.currentTransform,
             g.lastAhbW.load(), g.lastAhbH.load(),
             (unsigned long long)g.generatedCount.load(),
             (unsigned long long)g.postedCount.load(),
             (unsigned long long)g.uniqueCount.load(),
             (unsigned long long)g.dedupLockFailures.load());
    g.setDiag(buf);
}

void processFrame(Frame f) {
    int slotIdx = acquireSlot();
    if (slotIdx < 0) {
        releaseFrame(f);
        return;
    }
    auto start = std::chrono::steady_clock::now();
    int64_t startNs = (int64_t)std::chrono::duration_cast<std::chrono::nanoseconds>(
        start.time_since_epoch()).count();
    double queueMs = 0.0;
    if (f.pushNs > 0) {
        queueMs = std::chrono::duration<double, std::milli>(
            start - std::chrono::steady_clock::time_point(std::chrono::nanoseconds(f.pushNs))).count();
        if (queueMs < 0.0) queueMs = 0.0;
    }
    FrameSlot &slot = g.slots[slotIdx];
    slot.bypass = g.bypass;
    slot.multiplier = g.multiplier;
    slot.validMask = 0;
    slot.spacingNs = 16'666'667LL;
    slot.startNs = startNs;
    slot.pushNs = f.pushNs;
    slot.queueMs = queueMs;
    slot.serial = 0;

    ImportedAhb imp;
    if (!importAhb(f.ahb, imp)) {
        releaseSlot(slotIdx);
        releaseFrame(f);
        return;
    }

    vkResetCommandBuffer(g.cmdA, 0);
    VkCommandBufferBeginInfo bi{VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO};
    bi.flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
    if (vkBeginCommandBuffer(g.cmdA, &bi) != VK_SUCCESS) {
        destroyImported(imp);
        releaseSlot(slotIdx);
        releaseFrame(f);
        return;
    }

    barrier(g.cmdA, slot.inputCopy, VK_IMAGE_LAYOUT_UNDEFINED,
            VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, 0, VK_ACCESS_TRANSFER_WRITE_BIT,
            VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT);
    barrier(g.cmdA, imp.image, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
            0, VK_ACCESS_TRANSFER_READ_BIT, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,
            VK_PIPELINE_STAGE_TRANSFER_BIT, VK_QUEUE_FAMILY_EXTERNAL, g.queueFamily);
    VkImageBlit region{};
    region.srcSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1};
    region.srcOffsets[1] = {(int32_t)imp.width, (int32_t)imp.height, 1};
    region.dstSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1};
    region.dstOffsets[1] = {(int32_t)g.width, (int32_t)g.height, 1};
    vkCmdBlitImage(g.cmdA, imp.image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, slot.inputCopy,
                   VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, 1, &region, VK_FILTER_LINEAR);
    barrier(g.cmdA, imp.image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, VK_IMAGE_LAYOUT_GENERAL,
            VK_ACCESS_TRANSFER_READ_BIT, 0, VK_PIPELINE_STAGE_TRANSFER_BIT,
            VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, g.queueFamily, VK_QUEUE_FAMILY_EXTERNAL);
    barrier(g.cmdA, slot.inputCopy, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
            VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, VK_ACCESS_TRANSFER_WRITE_BIT,
            VK_ACCESS_SHADER_READ_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT,
            VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT);

    for (uint32_t i = 0; i + 1 < g.multiplier && i < kMaxOutputs; ++i) {
        barrier(g.cmdA, slot.outputs[i],
                slot.outputsInit ? VK_IMAGE_LAYOUT_GENERAL : VK_IMAGE_LAYOUT_UNDEFINED,
                VK_IMAGE_LAYOUT_GENERAL, 0, VK_ACCESS_SHADER_WRITE_BIT,
                VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT);
    }

    int64_t rawTs = f.timestampNs;
    bool resetBefore = false;
    if (rawTs > 0) {
        if (!g.haveSourceTs) {
            g.haveSourceTs = true;
            g.lastSourceTs = rawTs;
        } else {
            int64_t delta = rawTs - g.lastSourceTs;
            if (delta <= 0 || delta > 500'000'000LL) resetBefore = true;
        }
    }
    uint64_t ts = ++g.fxTimestamp;
    FxRtInputVk in{};
    in.structSize = sizeof(in);
    in.flags = resetBefore ? FXRT_RESET_BEFORE : 0;
    in.multiplier = g.multiplier;
    in.outputMask = (1u << (g.multiplier - 1)) - 1u;
    in.frameId = ++g.frameId;
    in.timestampNs = ts;
    in.slot = 0;
    in.width = g.width;
    in.height = g.height;
    in.format = VK_FORMAT_R8G8B8A8_UNORM;
    in.commands = g.cmdA;
    in.current = slot.inputCopy;
    for (uint32_t i = 0; i + 1 < g.multiplier && i < kMaxOutputs; ++i) {
        in.outputs[i] = slot.outputs[i];
    }

    FxRtResult result{};
    result.structSize = sizeof(result);
    int32_t rrc = g.api.record(g.stream, &in, &result);
    bool recorded = rrc == FXRT_OK || rrc == FXRT_WARMUP || rrc == FXRT_HISTORY_ONLY;
    uint32_t validMask = 0;
    if (!recorded) {
        LOGW("Frayxel record failed rc=%d err=%s", (int)rrc,
             g.api.lastError ? g.api.lastError() : "");
    } else {
        validMask = rrc == FXRT_WARMUP ? 0u : result.validMask;
    }
    slot.outputsInit = true;
    if (vkEndCommandBuffer(g.cmdA) != VK_SUCCESS) {
        validMask = 0;
    }

    VkSubmitInfo sub{VK_STRUCTURE_TYPE_SUBMIT_INFO};
    sub.commandBufferCount = 1;
    sub.pCommandBuffers = &g.cmdA;
    VkResult sr = VK_ERROR_UNKNOWN;
    {
        std::lock_guard<std::mutex> qlk(g.queueMu);
        vkResetFences(g.device, 1, &g.fenceA);
        sr = vkQueueSubmit(g.queue, 1, &sub, g.fenceA);
    }
    bool submitted = false;
    bool retired = false;
    if (sr == VK_SUCCESS) {
        if (recorded) {
            int32_t s = g.api.submitted(g.stream, 0, g.fenceA);
            if (s == FXRT_OK) submitted = true;
            else {
                LOGW("Frayxel submitted failed rc=%d", (int)s);
                g.api.cancel(g.stream, 0);
            }
        }
        if (!waitFence(g.fenceA)) {
            submitted = false;
            validMask = 0;
        } else if (submitted) {
            for (int tries = 0; tries < 200; ++tries) {
                int32_t rr = g.api.retire(g.stream, 0);
                if (rr == FXRT_OK) {
                    retired = true;
                    break;
                }
                if (rr != FXRT_NOT_READY) {
                    LOGW("Frayxel retire failed rc=%d", (int)rr);
                    validMask = 0;
                    break;
                }
                std::this_thread::sleep_for(std::chrono::milliseconds(1));
            }
        }
    } else {
        LOGW("vkQueueSubmit(cmdA) rc=%d", (int)sr);
        if (recorded) g.api.cancel(g.stream, 0);
        validMask = 0;
    }
    if (!submitted) validMask = 0;
    if (retired && g.gpuTiming && g.api.pollTiming) {
        FxRtTiming t{};
        t.structSize = sizeof(t);
        while (g.api.pollTiming(g.stream, &t) == FXRT_OK) {
            std::lock_guard<std::mutex> lk(g.statMu);
            g.flowMs = t.flowMs;
            g.fusionMs = t.fusionMs;
        }
    }
    destroyImported(imp);
    releaseFrame(f);

    int64_t intervalNs = 16'666'667LL;
    bool haveRaw = rawTs > 0;
    if (haveRaw && g.haveSourceTs) {
        int64_t delta = rawTs - g.lastSourceTs;
        if (delta >= 3'000'000LL && delta <= 50'000'000LL) intervalNs = delta;
        else if (delta > 50'000'000LL) intervalNs = 16'666'667LL;
    }
    if (haveRaw) g.lastSourceTs = rawTs;

    int64_t spacing = intervalNs / (int64_t)g.multiplier;
    if (spacing < 1'000'000LL) spacing = 1'000'000LL;
    slot.spacingNs = spacing;
    if (slot.bypass) validMask = 0;
    slot.validMask = validMask;
    slot.serial = g.frameId;
    enqueueSlot(slotIdx);
}

void presenterLoop() {
    installAltStack();
    for (;;) {
        int idx = -1;
        {
            std::unique_lock<std::mutex> lk(g.presentMu);
            g.presentCv.wait_for(lk, std::chrono::milliseconds(20), [&] {
                return g.presentStop || !g.presentQueue.empty();
            });
            if (g.presentStop) break;
            if (!g.presentQueue.empty()) {
                idx = g.presentQueue.front();
                g.presentQueue.pop_front();
            }
        }
        if (idx < 0) {
            applyPendingSurfaceIfNeeded();
            continue;
        }
        applyPendingSurfaceIfNeeded();
        FrameSlot &slot = g.slots[idx];
        if (g.curWin && g.swapchain != VK_NULL_HANDLE) {
            auto baseTime = std::chrono::steady_clock::time_point(
                std::chrono::nanoseconds(slot.startNs));
            auto spacing = std::chrono::nanoseconds(slot.spacingNs);
            auto deadline = baseTime + spacing;
            auto now = std::chrono::steady_clock::now();
            if (deadline < now) deadline = now;
            uint32_t interCount = 0;
            if (slot.validMask) {
                for (uint32_t j = 0; j + 1 < slot.multiplier && j < kMaxOutputs; ++j) {
                    if (!(slot.validMask & (1u << j))) continue;
                    std::this_thread::sleep_until(deadline);
                    if (presentImage(slot.outputs[j], true)) {
                        g.generatedCount.fetch_add(1);
                    }
                    ++interCount;
                    deadline += spacing;
                }
                if (interCount > 0) std::this_thread::sleep_until(deadline);
            }
            presentImage(slot.inputCopy, false);
            auto end = std::chrono::steady_clock::now();
            double latMs = slot.pushNs > 0
                ? std::chrono::duration<double, std::milli>(
                    end - std::chrono::steady_clock::time_point(
                        std::chrono::nanoseconds(slot.pushNs))).count()
                : 0.0;
            if (latMs < 0.0) latMs = 0.0;
            recordFrameStats(slot.queueMs, latMs);
            updateRuntimeDiag();
        }
        releaseSlot(idx);
    }
}

void workerLoop() {
    installAltStack();
    for (;;) {
        Frame f;
        {
            std::unique_lock<std::mutex> lk(g.mu);
            g.cv.wait(lk, [&] { return g.stop || g.hasPending; });
            if (g.stop) break;
            if (!g.hasPending) continue;
            f = g.pending;
            g.pending = {};
            g.hasPending = false;
        }
        processFrame(f);
    }
    Frame last{};
    {
        std::lock_guard<std::mutex> lk(g.mu);
        if (g.hasPending) {
            last = g.pending;
            g.pending = {};
            g.hasPending = false;
        }
    }
    if (last.ahb) releaseFrame(last);
}

int initContext(int width, int height, int multiplier, bool halfFlow, bool performance,
                bool wideMotion, bool gpuTiming) {
    if (g.initialized) return kAlreadyInit;
    if (width < 32 || height < 32) return kFramegenFailed;
    g.width = (uint32_t)width;
    g.height = (uint32_t)height;
    g.multiplier = (uint32_t)std::clamp(multiplier, 2, 6);
    if (g.multiplier > FX_MAX_FLOW_MULTIPLIER) g.multiplier = FX_MAX_FLOW_MULTIPLIER;
    g.performance = performance;
    g.halfFlow = halfFlow;
    g.wideMotion = wideMotion;
    g.gpuTiming = gpuTiming;
    g.frameId = 0;
    g.fxTimestamp = 0;
    g.haveSourceTs = false;
    g.lastSourceTs = 0;
    g.generatedCount = 0;
    g.postedCount = 0;
    g.uniqueCount = 0;
    g.captureCount = 0;
    g.dedupLockFailures = 0;
    {
        std::lock_guard<std::mutex> lk(g.hashMu);
        g.lastCaptureHash = 0;
        g.haveCaptureHash = false;
    }
    {
        std::lock_guard<std::mutex> lk(g.statMu);
        g.latencyMs = 0;
        g.queueMs = 0;
        g.flowMs = 0;
        g.fusionMs = 0;
        g.statWindowStartNs = 0;
        g.windowQueueSumMs = 0.0;
        g.windowLatencySumMs = 0.0;
        g.windowFrames = 0;
        g.postTimes.clear();
    }
    g.setDiag("FXFG initializing");
    if (!createInstanceAndDevice()) {
        destroyVulkanObjects();
        return kSessionFailed;
    }
    if (!createFrayxel()) {
        destroyVulkanObjects();
        return kFramegenFailed;
    }
    if (!createImages()) {
        if (g.stream && g.api.destroy) g.api.destroy(g.stream);
        g.stream = nullptr;
        destroyVulkanObjects();
        return kBufferAllocFailed;
    }
    {
        std::lock_guard<std::mutex> lk(g.mu);
        g.stop = false;
    }
    {
        std::lock_guard<std::mutex> lk(g.presentMu);
        g.presentStop = false;
        g.presentQueue.clear();
        for (auto &slot : g.slots) slot.inUse = false;
    }
    g.initialized = true;
    g.worker = std::thread(workerLoop);
    g.presenter = std::thread(presenterLoop);
    g.setDiag("FXFG ready");
    LOGI("init ok %dx%d mult=%u perf=%d half=%d wide=%d timing=%d slots=%d", width, height,
         g.multiplier, (int)performance, (int)halfFlow, (int)wideMotion, (int)gpuTiming,
         kMaxSlots);
    return kOk;
}

void destroyContext() {
    if (!g.initialized) {
        // Still drop any queued window/frame.
        std::lock_guard<std::mutex> lk(g.mu);
        if (g.hasPending) {
            releaseFrame(g.pending);
            g.pending = {};
            g.hasPending = false;
        }
        if (g.pendingWin) {
            ANativeWindow_release(g.pendingWin);
            g.pendingWin = nullptr;
            g.pendingW = g.pendingH = 0;
        }
        {
            std::lock_guard<std::mutex> plk(g.presentMu);
            g.presentQueue.clear();
            for (auto &slot : g.slots) slot.inUse = false;
        }
        return;
    }
    {
        std::lock_guard<std::mutex> lk(g.mu);
        g.stop = true;
    }
    g.cv.notify_all();
    {
        std::lock_guard<std::mutex> lk(g.presentMu);
        g.presentStop = true;
    }
    g.presentCv.notify_all();
    if (g.worker.joinable()) g.worker.join();
    if (g.presenter.joinable()) g.presenter.join();
    g.initialized = false;
    {
        std::lock_guard<std::mutex> lk(g.presentMu);
        g.presentQueue.clear();
        for (auto &slot : g.slots) slot.inUse = false;
    }
    {
        std::lock_guard<std::mutex> lk(g.mu);
        if (g.hasPending) {
            releaseFrame(g.pending);
            g.pending = {};
            g.hasPending = false;
        }
        if (g.pendingWin) {
            ANativeWindow_release(g.pendingWin);
            g.pendingWin = nullptr;
            g.pendingW = g.pendingH = 0;
        }
    }
    if (g.stream && g.api.destroy) {
        g.api.destroy(g.stream);
        g.stream = nullptr;
    }
    destroyVulkanObjects();
    if (g.curWin) {
        ANativeWindow_release(g.curWin);
        g.curWin = nullptr;
    }
    g.curW = g.curH = 0;
    g.setDiag("FXFG idle");
    LOGI("destroyed");
}

} // namespace

extern "C" JNIEXPORT jstring JNICALL
Java_com_lsfg_android_session_NativeBridge_nativeVersion(JNIEnv *env, jobject) {
    return env->NewStringUTF("fxfg-android 0.7.5");
}

extern "C" JNIEXPORT void JNICALL
Java_com_lsfg_android_session_NativeBridge_initCrashReporter(
        JNIEnv *env, jobject, jstring crashPath, jstring logPath) {
    const char *crash = crashPath ? env->GetStringUTFChars(crashPath, nullptr) : nullptr;
    const char *log = logPath ? env->GetStringUTFChars(logPath, nullptr) : nullptr;
    initCrashReporter(crash, log);
    if (crash) env->ReleaseStringUTFChars(crashPath, crash);
    if (log) env->ReleaseStringUTFChars(logPath, log);
    LOGI("native crash reporter installed");
}

extern "C" JNIEXPORT jint JNICALL
Java_com_lsfg_android_session_NativeBridge_extractShaders(JNIEnv *, jobject, jstring, jstring, jstring) {
    return 0;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_lsfg_android_session_NativeBridge_probeShaders(JNIEnv *, jobject, jstring) {
    return 0;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_lsfg_android_session_NativeBridge_initContext(
        JNIEnv *, jobject,
        jstring /*cacheDir*/, jint width, jint height,
        jint multiplier, jboolean halfFlow,
        jboolean performance, jboolean wideMotion,
        jboolean gpuTiming) {
    return initContext(width, height, multiplier, halfFlow == JNI_TRUE,
                       performance == JNI_TRUE, wideMotion == JNI_TRUE,
                       gpuTiming == JNI_TRUE);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_lsfg_android_session_NativeBridge_isNpuAvailable(JNIEnv *, jobject) {
    return JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_lsfg_android_session_NativeBridge_isFramegenFp16Supported(JNIEnv *, jobject, jstring) {
    return JNI_FALSE;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_lsfg_android_session_NativeBridge_getNpuSummary(JNIEnv *env, jobject) {
    return env->NewStringUTF("FXFG Vulkan Compute");
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_lsfg_android_session_NativeBridge_getSwapchainDiag(JNIEnv *env, jobject) {
    std::string d = g.getDiag();
    return env->NewStringUTF(d.c_str());
}

extern "C" JNIEXPORT void JNICALL
Java_com_lsfg_android_session_NativeBridge_setOutputSurface(
        JNIEnv *env, jobject, jobject surface, jint w, jint h) {
    ANativeWindow *win = surface != nullptr ? ANativeWindow_fromSurface(env, surface) : nullptr;
    {
        std::lock_guard<std::mutex> lk(g.mu);
        if (g.pendingWin) {
            ANativeWindow_release(g.pendingWin);
            g.pendingWin = nullptr;
        }
        if (win) ANativeWindow_acquire(win);
        g.pendingWin = win;
        g.pendingW = w > 0 ? (uint32_t)w : 0;
        g.pendingH = h > 0 ? (uint32_t)h : 0;
        g.pendingGen++;
    }
    if (win) ANativeWindow_release(win);
    g.cv.notify_all();
    g.presentCv.notify_all();
}

extern "C" JNIEXPORT void JNICALL
Java_com_lsfg_android_session_NativeBridge_pushFrame(
        JNIEnv *env, jobject, jobject hardwareBuffer, jlong timestampNs) {
    if (hardwareBuffer == nullptr) return;
    AHardwareBuffer *ahb = AHardwareBuffer_fromHardwareBuffer(env, hardwareBuffer);
    if (!ahb) return;
    AHardwareBuffer_acquire(ahb);
    g.captureCount.fetch_add(1);
    bool unique = true;
    uint64_t hash = 0;
    if (computeLumaHash(ahb, hash)) {
        std::lock_guard<std::mutex> hlk(g.hashMu);
        if (g.haveCaptureHash && hash == g.lastCaptureHash) {
            unique = false;
        } else {
            g.haveCaptureHash = true;
            g.lastCaptureHash = hash;
        }
    } else {
        g.dedupLockFailures.fetch_add(1);
    }
    if (unique) g.uniqueCount.fetch_add(1);
    {
        std::lock_guard<std::mutex> lk(g.mu);
        if (g.hasPending) {
            if (g.pending.ahb) AHardwareBuffer_release(g.pending.ahb);
        }
        g.pending.ahb = ahb;
        g.pending.timestampNs = (int64_t)timestampNs;
        g.pending.pushNs = (int64_t)std::chrono::duration_cast<std::chrono::nanoseconds>(
            std::chrono::steady_clock::now().time_since_epoch()).count();
        g.hasPending = true;
    }
    g.cv.notify_all();
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_lsfg_android_session_NativeBridge_getGeneratedFrameCount(JNIEnv *, jobject) {
    return (jlong)g.generatedCount.load();
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_lsfg_android_session_NativeBridge_getPostedFrameCount(JNIEnv *, jobject) {
    return (jlong)g.postedCount.load();
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_lsfg_android_session_NativeBridge_getUniqueCaptureCount(JNIEnv *, jobject) {
    return (jlong)g.uniqueCount.load();
}

extern "C" JNIEXPORT jdouble JNICALL
Java_com_lsfg_android_session_NativeBridge_getAverageQueueMs(JNIEnv *, jobject) {
    std::lock_guard<std::mutex> lk(g.statMu);
    return (jdouble)g.queueMs;
}

extern "C" JNIEXPORT jdouble JNICALL
Java_com_lsfg_android_session_NativeBridge_getAverageLatencyMs(JNIEnv *, jobject) {
    std::lock_guard<std::mutex> lk(g.statMu);
    return (jdouble)g.latencyMs;
}

extern "C" JNIEXPORT jdouble JNICALL
Java_com_lsfg_android_session_NativeBridge_getGpuFlowMs(JNIEnv *, jobject) {
    std::lock_guard<std::mutex> lk(g.statMu);
    return (jdouble)g.flowMs;
}

extern "C" JNIEXPORT jdouble JNICALL
Java_com_lsfg_android_session_NativeBridge_getGpuFusionMs(JNIEnv *, jobject) {
    std::lock_guard<std::mutex> lk(g.statMu);
    return (jdouble)g.fusionMs;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_lsfg_android_session_NativeBridge_getRecentPostIntervalsNs(
        JNIEnv *env, jobject, jlongArray out) {
    if (!out) return 0;
    jsize cap = env->GetArrayLength(out);
    if (cap <= 0) return 0;
    std::vector<int64_t> times;
    {
        std::lock_guard<std::mutex> lk(g.statMu);
        times.assign(g.postTimes.begin(), g.postTimes.end());
    }
    std::vector<jlong> res;
    for (size_t i = 1; i < times.size() && (jsize)res.size() < cap; ++i) {
        res.push_back((jlong)(times[times.size() - i] - times[times.size() - i - 1]));
    }
    jsize n = std::min<jsize>((jsize)res.size(), cap);
    if (n > 0) env->SetLongArrayRegion(out, 0, n, res.data());
    return n;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_lsfg_android_session_NativeBridge_getProfileWindowNs(
        JNIEnv *env, jobject, jlongArray out) {
    if (!out) return 0;
    jsize cap = env->GetArrayLength(out);
    if (cap < 6) return 0;
    std::array<jlong, 6> zeros{};
    env->SetLongArrayRegion(out, 0, 6, zeros.data());
    return 6;
}

extern "C" JNIEXPORT void JNICALL
Java_com_lsfg_android_session_NativeBridge_setBypass(JNIEnv *, jobject, jboolean bypass) {
    g.bypass = bypass == JNI_TRUE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_lsfg_android_session_NativeBridge_setAntiArtifacts(JNIEnv *, jobject, jboolean enabled) {
    g.antiArtifacts = enabled == JNI_TRUE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_lsfg_android_session_NativeBridge_setVsyncPeriodNs(JNIEnv *, jobject, jlong periodNs) {
    g.vsyncPeriodNs = (int64_t)periodNs;
}

extern "C" JNIEXPORT void JNICALL
Java_com_lsfg_android_session_NativeBridge_setPacingParams(
        JNIEnv *, jobject, jint targetFpsCap, jfloat emaAlpha, jfloat outlierRatio,
        jfloat vsyncSlackMs, jint queueDepth) {
    g.targetFpsCap = targetFpsCap;
    g.emaAlpha = emaAlpha;
    g.outlierRatio = outlierRatio;
    g.vsyncSlackMs = vsyncSlackMs;
    g.queueDepth = queueDepth;
}

extern "C" JNIEXPORT void JNICALL
Java_com_lsfg_android_session_NativeBridge_setShizukuTimingEnabled(JNIEnv *, jobject, jboolean enabled) {
    g.shizukuTiming = enabled == JNI_TRUE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_lsfg_android_session_NativeBridge_reportShizukuTiming(
        JNIEnv *, jobject, jlong, jlong, jlong) {
}

extern "C" JNIEXPORT void JNICALL
Java_com_lsfg_android_session_NativeBridge_destroyContext(JNIEnv *, jobject) {
    destroyContext();
}
