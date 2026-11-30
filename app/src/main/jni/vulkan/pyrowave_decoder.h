#pragma once

#include <cstddef>
#include <cstdint>
#include <memory>
#include <mutex>
#include <string>
#include <vector>

#include "pyrowaveframing.h"
#include "vk_api.h"

struct pyrowave_device_opaque;
struct pyrowave_decoder_opaque;

namespace vkr {

// Features for a device PyroWave shares: everything the device supports except robustness, in
// the chain PyroWave's Vulkan backend (Granite) reads them from (VkPhysicalDeviceFeatures2
// first). Before Vulkan 1.3, what became core comes from extensions, which are enabled with their
// own feature structs, as Granite looks for them: below 1.2 it reads each extension's struct
// rather than VkPhysicalDeviceVulkan11/12Features, and below 1.3 the same for 1.3's. Points into
// itself, so it stays put.
struct PyrowaveDeviceFeatures {
    VkPhysicalDeviceFeatures2 features2 {VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_FEATURES_2};
    // Vulkan 1.2 and later
    VkPhysicalDeviceVulkan11Features vk11 {VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_1_FEATURES};
    VkPhysicalDeviceVulkan12Features vk12 {VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_2_FEATURES};
    // Vulkan 1.3 and later
    VkPhysicalDeviceVulkan13Features vk13 {VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_3_FEATURES};
    // Before Vulkan 1.2
    VkPhysicalDeviceSamplerYcbcrConversionFeatures ycbcr {VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_SAMPLER_YCBCR_CONVERSION_FEATURES};
    VkPhysicalDevice16BitStorageFeatures storage16 {VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_16BIT_STORAGE_FEATURES};
    VkPhysicalDevice8BitStorageFeatures storage8 {VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_8BIT_STORAGE_FEATURES};
    VkPhysicalDeviceShaderFloat16Int8Features float16Int8 {VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_SHADER_FLOAT16_INT8_FEATURES};
    VkPhysicalDeviceTimelineSemaphoreFeatures timeline {VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_TIMELINE_SEMAPHORE_FEATURES};
    VkPhysicalDeviceHostQueryResetFeatures hostQueryReset {VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_HOST_QUERY_RESET_FEATURES};
    VkPhysicalDeviceDescriptorIndexingFeatures descriptorIndexing {VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_DESCRIPTOR_INDEXING_FEATURES};
    VkPhysicalDeviceScalarBlockLayoutFeatures scalarBlockLayout {VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_SCALAR_BLOCK_LAYOUT_FEATURES};
    // Before Vulkan 1.3
    VkPhysicalDeviceSubgroupSizeControlFeatures subgroupSizeControl {VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_SUBGROUP_SIZE_CONTROL_FEATURES};
    VkPhysicalDeviceShaderDemoteToHelperInvocationFeatures demote {VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_SHADER_DEMOTE_TO_HELPER_INVOCATION_FEATURES};
    VkPhysicalDeviceSynchronization2Features sync2 {VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_SYNCHRONIZATION_2_FEATURES};

    // The extensions that provide them, to enable along with them
    std::vector<const char*> extensions;

    PyrowaveDeviceFeatures() = default;
    PyrowaveDeviceFeatures(const PyrowaveDeviceFeatures&) = delete;
    PyrowaveDeviceFeatures& operator=(const PyrowaveDeviceFeatures&) = delete;

    // Fills in what the device supports, for a device used at apiVersion (1.1 to 1.3). False,
    // logging why, if it's short of what we need around PyroWave (YCbCr conversion and timeline
    // semaphores) or of what PyroWave can't do without (subgroup size control, synchronization2). The
    // vendored PyroWave checks the rest when a decoder is made, which the renderer tries once
    // (VulkanRenderer::probePyrowave()) before offering the codec.
    bool query(const VkApi& vk, VkPhysicalDevice device, uint32_t apiVersion);
};

// A decoded picture: a full size Y plane and Cb and Cr planes (half size for 4:2:0, full size
// for 4:4:4), which stay in the GENERAL layout
struct PyrowavePlanes {
    VkImage images[3] {};
    VkDeviceMemory memory[3] {};
    VkImageView views[3] {};
    VkDescriptorSet descriptorSet = VK_NULL_HANDLE;
    // Size of the Y plane. Planes made before the stream changed size keep theirs until reused.
    uint32_t width = 0;
    uint32_t height = 0;
    bool inUse = false;
};

// Decodes PyroWave frames on the renderer's own VkDevice, into planes it samples.
//
// PyroWave (libpyrowave-shared.so, loaded at runtime) records its decode on the device's queue.
// Each decode signals a timeline semaphore that the render of that frame waits for.
class PyrowaveDecoder {
public:
    // Loads the library and checks it has the API version we were built against. Only tried once.
    static bool loadLibrary();

    // The renderer's Vulkan objects PyroWave shares. The create infos must stay valid for the
    // decoder's life. Every submission to the queue, PyroWave's too, happens under queueMutex.
    struct DeviceInfo {
        VkInstance instance = VK_NULL_HANDLE;
        VkPhysicalDevice physicalDevice = VK_NULL_HANDLE;
        VkDevice device = VK_NULL_HANDLE;
        const VkInstanceCreateInfo* instanceInfo = nullptr;
        const VkDeviceCreateInfo* deviceInfo = nullptr;
        VkQueue queue = VK_NULL_HANDLE;
        uint32_t queueFamily = 0;
        std::mutex* queueMutex = nullptr;
    };

    // Null if PyroWave can't decode on this device. For 4:2:0, width and height must be even.
    // chroma444 is the negotiated chroma (VIDEO_FORMAT_PYROWAVE_444 / _10BIT_444); the stream
    // must keep to it.
    static std::unique_ptr<PyrowaveDecoder> create(const VkApi& vk, const DeviceInfo& info, int width, int height,
                                                   bool tenBit, bool chroma444);

    // Whether planes in the format a decoder with tenBit uses (R16_UNORM, else R8_UNORM) can be
    // sampled and decoded into, as color attachments or storage images. create() fails without.
    static bool planeFormatUsable(const VkApi& vk, VkPhysicalDevice physicalDevice, bool tenBit);

    // The GPU must be done with the planes
    ~PyrowaveDecoder();

    PyrowaveDecoder(const PyrowaveDecoder&) = delete;
    PyrowaveDecoder& operator=(const PyrowaveDecoder&) = delete;

    // Three combined image samplers, Y, Cb and Cr, in the planes' descriptor sets
    VkDescriptorSetLayout setLayout() const { return setLayout_; }
    VkSemaphore timeline() const { return timeline_; }
    uint32_t width() const { return width_; }
    uint32_t height() const { return height_; }
    bool tenBit() const { return tenBit_; }
    bool chroma444() const { return chroma444_; }
    bool fragmentPath() const { return fragmentPath_; }

    // Whether a frame is whole. Matches MoonBridge.PARTIAL_KIND_*.
    enum class Partial : int {
        None = 0,
        Lost = 1,  // Packets were lost
        Cut = 2,   // Cut short at its deadline (LiSetPartialFrameDeadline())
    };

    // Decodes one frame into free planes. The render must wait for *readyValue on timeline()
    // before sampling them. Null if the frame couldn't be decoded, or every planes are held.
    // Not thread safe: frames come from one thread.
    //
    // The frame is parsed by the shared PyroWave framing parser (moonlight-pyrowave
    // core/pyrowaveframing.h, as moonlight-qt does): record framing (padding records stripped)
    // or length-prefixed framing, every record validated before it reaches the decoder.
    //
    // A partial frame (packets lost, or cut short at its deadline) comes with its packet map:
    // one segment per RTP packet, in order, saying whether it was lost (zero-filled) and whether
    // the host flagged it as starting with a record, and criticalPackets, how many leading
    // packets the host said hold the sequence header and the coarsest wavelet level (0 if it
    // didn't). Records that lost any byte are left out, which blurs their area a little; parsing
    // resumes at the next packet flagged as starting with a record. It's decoded whenever the
    // coarsest level arrived whole. A whole frame comes with no packet map.
    PyrowavePlanes* decode(const uint8_t* data, size_t size, const std::vector<PyroWaveFraming::Segment>& packets,
                           size_t criticalPackets, uint64_t* readyValue);

    // Whether the frame decode() last parsed was missing records (decoded from what arrived)
    bool lastFramePartial() const { return parsed_.partial; }

    // Returns planes to the pool once nothing reads them any more. Thread safe.
    void release(PyrowavePlanes* planes);

    // A host may stream a smaller size than negotiated without saying so (Sunshine's
    // max_stream_resolution caps the encode size after the launch request). H.264/HEVC/AV1
    // decoders read the size from the bitstream; PyroWave's decoder is made for one size. When
    // the sequence headers of consecutive frames agree on another size that fits within the
    // negotiated one, decode() recreates the decoder at that size, new planes are made at it,
    // and the renderer scales them to the window. A size it can't follow is reported instead of
    // dropping every frame.
    enum class GeometryEvent : int {
        None = 0,
        Resized = 1,      // Now decoding width() x height(); ask for an IDR frame
        Unsupported = 2,  // The host's size can't be decoded; geometryError() says why
    };

    // The event the last decode() calls raised, cleared by reading it. Same thread as decode().
    GeometryEvent takeGeometryEvent();
    const std::string& geometryError() const { return geometryError_; }

    // Whether planes to decode into couldn't be made (usually out of GPU memory, most likely
    // with full-size 4:4:4 planes at a high resolution) for at least 10 frames in a row over at
    // least a second, so the picture is frozen. Stays set. Same thread as decode().
    bool planesUnavailable() const { return planesUnavailable_; }

private:
    PyrowaveDecoder(const VkApi& vk, const DeviceInfo& info);

    bool init(int width, int height, bool tenBit, bool chroma444);
    bool createDecoder();
    // Whether the decoder now decodes the size a frame's sequence header announced (the parser
    // found it differs from the decoder's), once enough frames in a row agreed on it
    bool followGeometry(const PyroWaveFraming::StreamGeometry& announced);
    PyrowavePlanes* acquirePlanes();
    bool createPlanes(PyrowavePlanes& planes);
    // Counts a frame that got no planes because they couldn't be made
    void notePlaneFailure();
    void destroyPlanes(PyrowavePlanes& planes);
    // Size of a plane of planes made at width x height
    uint32_t planeWidth(int plane, uint32_t width) const { return plane == 0 || chroma444_ ? width : width / 2; }
    uint32_t planeHeight(int plane, uint32_t height) const { return plane == 0 || chroma444_ ? height : height / 2; }

    const VkApi& vk_;
    const DeviceInfo info_;

    pyrowave_device_opaque* device_ = nullptr;
    pyrowave_decoder_opaque* decoder_ = nullptr;

    // The size being decoded, which follows the stream, and the size negotiated
    uint32_t width_ = 0;
    uint32_t height_ = 0;
    uint32_t negotiatedWidth_ = 0;
    uint32_t negotiatedHeight_ = 0;

    GeometryEvent geometryEvent_ = GeometryEvent::None;
    bool geometryUnsupported_ = false;
    std::string geometryError_;
    // A size the stream changed to, and for how many frames in a row
    uint32_t pendingWidth_ = 0;
    uint32_t pendingHeight_ = 0;
    bool pendingChroma444_ = false;
    uint32_t pendingFrames_ = 0;
    bool tenBit_ = false;
    bool chroma444_ = false;
    bool fragmentPath_ = false;
    VkFormat format_ = VK_FORMAT_UNDEFINED;
    VkImageUsageFlags usage_ = 0;

    VkSampler sampler_ = VK_NULL_HANDLE;
    VkDescriptorSetLayout setLayout_ = VK_NULL_HANDLE;
    VkDescriptorPool descriptorPool_ = VK_NULL_HANDLE;

    // Moves new planes into the GENERAL layout
    VkCommandPool commandPool_ = VK_NULL_HANDLE;
    VkCommandBuffer commandBuffer_ = VK_NULL_HANDLE;
    VkFence fence_ = VK_NULL_HANDLE;

    // Signaled with each decode's value. Decodes wait for the one before, which also keeps one
    // from writing planes an earlier, dropped frame is still being decoded into.
    VkSemaphore timeline_ = VK_NULL_HANDLE;
    uint64_t lastValue_ = 0;

    // Made as needed, up to kMaxPlanes
    std::mutex poolMutex_;
    std::vector<std::unique_ptr<PyrowavePlanes>> planes_;

    bool loggedFailure_ = false;
    int64_t lastStatsNs_ = 0;

    // Frames in a row that got no planes because they couldn't be made, when the first of them
    // did, and whether the run got long enough to stop the stream (notePlaneFailure())
    uint32_t planeFailures_ = 0;
    int64_t firstPlaneFailureNs_ = 0;
    bool planesUnavailable_ = false;

    // The last frame parsed; kept to reuse its allocations
    PyroWaveFraming::Frame parsed_;
    std::string parseError_;

    // Partial frames, since the last stats
    uint32_t partialDecoded_ = 0;
    uint32_t partialDropped_ = 0;
};

}  // namespace vkr
