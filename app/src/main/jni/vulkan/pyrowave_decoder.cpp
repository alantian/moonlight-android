#include "pyrowave_decoder.h"

#include <algorithm>
#include <cstdio>
#include <cstring>
#include <ctime>
#include <dlfcn.h>
#include <type_traits>
#include <android/log.h>
#include <sys/system_properties.h>

// pyrowave.h names VkQueueGlobalPriority as the Vulkan 1.4 headers do; the NDK's are older
#ifndef VK_API_VERSION_1_4
typedef VkQueueGlobalPriorityKHR VkQueueGlobalPriority;
#endif
#include "pyrowave.h"

#include "frame_pacer.h"

#define LOG_TAG "PyroWave"
#define ALOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)
#define ALOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define ALOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)

namespace vkr {

namespace {
    // Entry points of libpyrowave-shared.so, resolved at runtime
    struct PyrowaveApi {
        decltype(&::pyrowave_get_api_version) getApiVersion;
        decltype(&::pyrowave_create_device) createDevice;
        decltype(&::pyrowave_device_destroy) deviceDestroy;
        decltype(&::pyrowave_device_report_performance_stats) reportPerformanceStats;
        decltype(&::pyrowave_decoder_device_prefers_fragment_path) prefersFragmentPath;
        decltype(&::pyrowave_decoder_create) decoderCreate;
        decltype(&::pyrowave_decoder_clear) decoderClear;
        decltype(&::pyrowave_decoder_push_packet) decoderPushPacket;
        decltype(&::pyrowave_decoder_decode_is_ready) decoderDecodeIsReady;
        decltype(&::pyrowave_decoder_decode_is_ready_with_sideband) decoderDecodeIsReadyWithSideband;
        decltype(&::pyrowave_decoder_decode_gpu_buffer) decoderDecodeGpuBuffer;
        decltype(&::pyrowave_decoder_destroy) decoderDestroy;
    };

    PyrowaveApi api {};

    // Frames that can hold planes at once: the pacer's queue, the renders in flight, the one on
    // screen, and the one being decoded
    constexpr size_t kMaxPlanes = FramePacer::kMaxQueuedFrames + 4;

    // How often the decoder's GPU timings are logged
    constexpr int64_t kStatsIntervalNs = 10'000'000'000;

    int64_t nowNs() {
        timespec ts {};
        clock_gettime(CLOCK_MONOTONIC, &ts);
        return static_cast<int64_t>(ts.tv_sec) * 1'000'000'000LL + ts.tv_nsec;
    }

    void logStat(void*, const char* message) {
        ALOGI("%s", message);
    }

    void lockQueue(void* userdata) {
        static_cast<std::mutex*>(userdata)->lock();
    }

    void unlockQueue(void* userdata) {
        static_cast<std::mutex*>(userdata)->unlock();
    }
}

bool PyrowaveDeviceFeatures::query(const VkApi& vk, VkPhysicalDevice device, uint32_t apiVersion) {
    uint32_t count = 0;
    vk.vkEnumerateDeviceExtensionProperties(device, nullptr, &count, nullptr);
    std::vector<VkExtensionProperties> available(count);
    vk.vkEnumerateDeviceExtensionProperties(device, nullptr, &count, available.data());
    const auto has = [&](const char* name) {
        for (const auto& ext : available) {
            if (strcmp(ext.extensionName, name) == 0) {
                return true;
            }
        }
        return false;
    };

    // The chain, and the extensions for what isn't core: each struct goes in only where its
    // extension is enabled
    extensions.clear();
    void** next = &features2.pNext;
    const auto chain = [&](auto& features) {
        *next = &features;
        next = &features.pNext;
    };
    const auto chainExtension = [&](auto& features, const char* name) {
        if (has(name)) {
            chain(features);
            extensions.push_back(name);
        }
    };
    if (apiVersion >= VK_API_VERSION_1_2) {
        chain(vk11);
        chain(vk12);
    }
    else {
        // Sampler YCbCr conversion and 16-bit storage are core in 1.1, with structs of their own,
        // but Granite only reads those when their extensions are enabled too
        chain(ycbcr);
        if (has(VK_KHR_SAMPLER_YCBCR_CONVERSION_EXTENSION_NAME)) {
            extensions.push_back(VK_KHR_SAMPLER_YCBCR_CONVERSION_EXTENSION_NAME);
        }
        chain(storage16);
        if (has(VK_KHR_16BIT_STORAGE_EXTENSION_NAME)) {
            extensions.push_back(VK_KHR_16BIT_STORAGE_EXTENSION_NAME);
        }
        chainExtension(storage8, VK_KHR_8BIT_STORAGE_EXTENSION_NAME);
        chainExtension(float16Int8, VK_KHR_SHADER_FLOAT16_INT8_EXTENSION_NAME);
        chainExtension(timeline, VK_KHR_TIMELINE_SEMAPHORE_EXTENSION_NAME);
        chainExtension(hostQueryReset, VK_EXT_HOST_QUERY_RESET_EXTENSION_NAME);
        chainExtension(descriptorIndexing, VK_EXT_DESCRIPTOR_INDEXING_EXTENSION_NAME);
        chainExtension(scalarBlockLayout, VK_EXT_SCALAR_BLOCK_LAYOUT_EXTENSION_NAME);
        // Granite needs it before 1.2, without a features struct
        if (has(VK_KHR_CREATE_RENDERPASS_2_EXTENSION_NAME)) {
            extensions.push_back(VK_KHR_CREATE_RENDERPASS_2_EXTENSION_NAME);
        }
        if (has(VK_KHR_IMAGE_FORMAT_LIST_EXTENSION_NAME)) {
            extensions.push_back(VK_KHR_IMAGE_FORMAT_LIST_EXTENSION_NAME);
        }
        // Granite only reads the driver ID with it enabled, and PyroWave picks the fragment
        // path by it
        if (has(VK_KHR_DRIVER_PROPERTIES_EXTENSION_NAME)) {
            extensions.push_back(VK_KHR_DRIVER_PROPERTIES_EXTENSION_NAME);
        }
    }
    if (apiVersion >= VK_API_VERSION_1_3) {
        chain(vk13);
    }
    else {
        chainExtension(subgroupSizeControl, VK_EXT_SUBGROUP_SIZE_CONTROL_EXTENSION_NAME);
        chainExtension(demote, VK_EXT_SHADER_DEMOTE_TO_HELPER_INVOCATION_EXTENSION_NAME);
        chainExtension(sync2, VK_KHR_SYNCHRONIZATION_2_EXTENSION_NAME);
    }
    *next = nullptr;
    vk.vkGetPhysicalDeviceFeatures2(device, &features2);

    // Robustness costs performance and nothing here needs it, and protected memory needs
    // protected queues we don't make
    features2.features.robustBufferAccess = VK_FALSE;
    vk13.robustImageAccess = VK_FALSE;
    vk11.protectedMemory = VK_FALSE;

    const unsigned major = VK_API_VERSION_MAJOR(apiVersion);
    const unsigned minor = VK_API_VERSION_MINOR(apiVersion);
    // What our side needs: rendering samples through a YCbCr conversion, and decodes are
    // ordered and waited for on a timeline semaphore. (Moonlight X falls back to fences without
    // timeline semaphores; that rides on its decode slots, which this tree doesn't have, so such
    // devices aren't offered PyroWave.)
    const bool hasYcbcr = apiVersion >= VK_API_VERSION_1_2 ? vk11.samplerYcbcrConversion : ycbcr.samplerYcbcrConversion;
    const bool hasTimeline = apiVersion >= VK_API_VERSION_1_2 ? vk12.timelineSemaphore : timeline.timelineSemaphore;
    // PyroWave's decoder can't do without subgroup size control
    const bool hasSubgroupSizeControl = apiVersion >= VK_API_VERSION_1_3
            ? vk13.subgroupSizeControl && vk13.computeFullSubgroups
            : subgroupSizeControl.subgroupSizeControl && subgroupSizeControl.computeFullSubgroups;
    if (!hasYcbcr) {
        ALOGI("No PyroWave on Vulkan %u.%u without sampler YCbCr conversion", major, minor);
        return false;
    }
    if (!hasTimeline) {
        ALOGI("No PyroWave on a Vulkan %u.%u device without timeline semaphores", major, minor);
        return false;
    }
    if (!hasSubgroupSizeControl) {
        ALOGI("No PyroWave on a Vulkan %u.%u device without subgroup size control", major, minor);
        return false;
    }
    // The vendored Granite (b6cffd5, with PyroWave 186f0393) still needs it below 1.3; later
    // Granite emulates it
    const bool hasSync2 = apiVersion >= VK_API_VERSION_1_3 ? vk13.synchronization2 : sync2.synchronization2;
    if (!hasSync2) {
        ALOGI("No PyroWave on a Vulkan %u.%u device without synchronization2", major, minor);
        return false;
    }
    if (apiVersion < VK_API_VERSION_1_2 && !has(VK_KHR_CREATE_RENDERPASS_2_EXTENSION_NAME)) {
        ALOGI("No PyroWave on a Vulkan 1.1 device without %s", VK_KHR_CREATE_RENDERPASS_2_EXTENSION_NAME);
        return false;
    }
    return true;
}

bool PyrowaveDecoder::loadLibrary() {
    static std::once_flag once;
    static bool loaded = false;

    std::call_once(once, []() {
        // Kept loaded for the life of the process
        void* lib = dlopen("libpyrowave-shared.so", RTLD_NOW | RTLD_LOCAL);
        if (!lib) {
            ALOGI("libpyrowave-shared.so not available, so neither is the codec: %s", dlerror());
            return;
        }

        bool resolved = true;
        auto resolve = [&](auto& fn, const char* name) {
            fn = reinterpret_cast<std::remove_reference_t<decltype(fn)>>(dlsym(lib, name));
            if (!fn) {
                ALOGE("Missing entry point %s", name);
                resolved = false;
            }
        };
        resolve(api.getApiVersion, "pyrowave_get_api_version");
        resolve(api.createDevice, "pyrowave_create_device");
        resolve(api.deviceDestroy, "pyrowave_device_destroy");
        resolve(api.reportPerformanceStats, "pyrowave_device_report_performance_stats");
        resolve(api.prefersFragmentPath, "pyrowave_decoder_device_prefers_fragment_path");
        resolve(api.decoderCreate, "pyrowave_decoder_create");
        resolve(api.decoderClear, "pyrowave_decoder_clear");
        resolve(api.decoderPushPacket, "pyrowave_decoder_push_packet");
        resolve(api.decoderDecodeIsReady, "pyrowave_decoder_decode_is_ready");
        resolve(api.decoderDecodeIsReadyWithSideband, "pyrowave_decoder_decode_is_ready_with_sideband");
        resolve(api.decoderDecodeGpuBuffer, "pyrowave_decoder_decode_gpu_buffer");
        resolve(api.decoderDestroy, "pyrowave_decoder_destroy");
        if (!resolved) {
            return;
        }

        // The API and ABI can change between minor versions until 1.0
        uint32_t major = 0, minor = 0, patch = 0;
        api.getApiVersion(&major, &minor, &patch);
        if (major != PYROWAVE_API_VERSION_MAJOR || minor != PYROWAVE_API_VERSION_MINOR) {
            ALOGE("Library version %u.%u.%u doesn't match the %u.%u API we were built with", major, minor, patch,
                  PYROWAVE_API_VERSION_MAJOR, PYROWAVE_API_VERSION_MINOR);
            return;
        }

        ALOGI("Loaded library version %u.%u.%u", major, minor, patch);
        loaded = true;
    });

    return loaded;
}

std::unique_ptr<PyrowaveDecoder> PyrowaveDecoder::create(const VkApi& vk, const DeviceInfo& info, int width,
                                                         int height, bool tenBit, bool chroma444) {
    if (!loadLibrary()) {
        return nullptr;
    }

    std::unique_ptr<PyrowaveDecoder> decoder(new PyrowaveDecoder(vk, info));
    if (!decoder->init(width, height, tenBit, chroma444)) {
        return nullptr;
    }
    return decoder;
}

bool PyrowaveDecoder::planeFormatUsable(const VkApi& vk, VkPhysicalDevice physicalDevice, bool tenBit) {
    VkFormatProperties formatProps {};
    vk.vkGetPhysicalDeviceFormatProperties(physicalDevice, tenBit ? VK_FORMAT_R16_UNORM : VK_FORMAT_R8_UNORM,
                                           &formatProps);
    const VkFormatFeatureFlags features = formatProps.optimalTilingFeatures;
    return (features & VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT) &&
           (features & (VK_FORMAT_FEATURE_COLOR_ATTACHMENT_BIT | VK_FORMAT_FEATURE_STORAGE_IMAGE_BIT));
}

PyrowaveDecoder::PyrowaveDecoder(const VkApi& vk, const DeviceInfo& info) : vk_(vk), info_(info) {
}

bool PyrowaveDecoder::init(int width, int height, bool tenBit, bool chroma444) {
    if (width <= 0 || height <= 0 || (!chroma444 && ((width & 1) || (height & 1)))) {
        ALOGE("%s can't decode %dx%d", chroma444 ? "4:4:4" : "4:2:0 (even sizes only)", width, height);
        return false;
    }
    chroma444_ = chroma444;
    width_ = static_cast<uint32_t>(width);
    height_ = static_cast<uint32_t>(height);
    negotiatedWidth_ = width_;
    negotiatedHeight_ = height_;
    tenBit_ = tenBit;

    // Shares our device and queue. PyroWave reads the queue while it's being created.
    pyrowave_device_create_queue_info queueInfo {info_.queue, info_.queueFamily, 0};
    pyrowave_device_create_info deviceInfo {};
    deviceInfo.GetInstanceProcAddr = vk_.vkGetInstanceProcAddr;
    deviceInfo.instance = info_.instance;
    deviceInfo.physical_device = info_.physicalDevice;
    deviceInfo.device = info_.device;
    deviceInfo.instance_create_info = info_.instanceInfo;
    deviceInfo.device_create_info = info_.deviceInfo;
    deviceInfo.queue_info = &queueInfo;
    deviceInfo.queue_info_count = 1;
    deviceInfo.queue_lock_callback = &lockQueue;
    deviceInfo.queue_unlock_callback = &unlockQueue;
    deviceInfo.userdata = info_.queueMutex;
    pyrowave_result result = api.createDevice(&deviceInfo, &device_);
    if (result != PYROWAVE_SUCCESS) {
        ALOGE("pyrowave_create_device failed: %d", result);
        device_ = nullptr;
        return false;
    }

    // The planes are sampled, and decoded into either as color attachments (the fragment path,
    // which mobile GPUs with weak compute prefer) or as storage images
    format_ = tenBit ? VK_FORMAT_R16_UNORM : VK_FORMAT_R8_UNORM;
    VkFormatProperties formatProps {};
    vk_.vkGetPhysicalDeviceFormatProperties(info_.physicalDevice, format_, &formatProps);
    const VkFormatFeatureFlags features = formatProps.optimalTilingFeatures;
    const bool canFragment = (features & VK_FORMAT_FEATURE_COLOR_ATTACHMENT_BIT) != 0;
    const bool canCompute = (features & VK_FORMAT_FEATURE_STORAGE_IMAGE_BIT) != 0;
    if (!planeFormatUsable(vk_, info_.physicalDevice, tenBit)) {
        ALOGE("Format %d can't be decoded into and sampled", format_);
        return false;
    }
    // PyroWave picks the fragment path for Qualcomm and Mali. PowerVR is the same: on a Pixel 10
    // Pro at 2276x1280 10-bit, a frame took 6 ms that way and 15 ms on the compute path. To
    // compare the two: adb shell setprop debug.moonlight.pyrowave_path fragment (or compute)
    // (Core in Vulkan 1.2, and from VK_KHR_driver_properties before)
    VkPhysicalDeviceDriverProperties driverProps {VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_DRIVER_PROPERTIES};
    VkPhysicalDeviceProperties2 props2 {VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PROPERTIES_2};
    props2.pNext = &driverProps;
    vk_.vkGetPhysicalDeviceProperties2(info_.physicalDevice, &props2);
    bool prefersFragment = api.prefersFragmentPath(device_) ||
                           driverProps.driverID == VK_DRIVER_ID_IMAGINATION_PROPRIETARY;
    char forced[PROP_VALUE_MAX] = {};
    __system_property_get("debug.moonlight.pyrowave_path", forced);
    if (strcmp(forced, "fragment") == 0 || strcmp(forced, "compute") == 0) {
        prefersFragment = strcmp(forced, "fragment") == 0;
        ALOGI("The %s path was asked for", forced);
    }
    fragmentPath_ = prefersFragment ? canFragment : !canCompute;
    usage_ = VK_IMAGE_USAGE_SAMPLED_BIT |
             (fragmentPath_ ? VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT : VK_IMAGE_USAGE_STORAGE_BIT);

    if (!createDecoder()) {
        return false;
    }

    VkSamplerCreateInfo samplerInfo {VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO};
    const VkFilter filter = (features & VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT) ? VK_FILTER_LINEAR
                                                                                            : VK_FILTER_NEAREST;
    samplerInfo.magFilter = filter;
    samplerInfo.minFilter = filter;
    samplerInfo.mipmapMode = VK_SAMPLER_MIPMAP_MODE_NEAREST;
    samplerInfo.addressModeU = VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;
    samplerInfo.addressModeV = VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;
    samplerInfo.addressModeW = VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;
    samplerInfo.maxLod = 0.0f;
    if (vk_.vkCreateSampler(info_.device, &samplerInfo, nullptr, &sampler_) != VK_SUCCESS) {
        return false;
    }

    const VkSampler samplers[3] = {sampler_, sampler_, sampler_};
    VkDescriptorSetLayoutBinding binding {};
    binding.binding = 0;
    binding.descriptorType = VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
    binding.descriptorCount = 3;
    binding.stageFlags = VK_SHADER_STAGE_FRAGMENT_BIT;
    binding.pImmutableSamplers = samplers;
    VkDescriptorSetLayoutCreateInfo layoutInfo {VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO};
    layoutInfo.bindingCount = 1;
    layoutInfo.pBindings = &binding;
    if (vk_.vkCreateDescriptorSetLayout(info_.device, &layoutInfo, nullptr, &setLayout_) != VK_SUCCESS) {
        return false;
    }

    VkDescriptorPoolSize poolSize {VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, static_cast<uint32_t>(kMaxPlanes * 3)};
    VkDescriptorPoolCreateInfo poolInfo {VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO};
    poolInfo.flags = VK_DESCRIPTOR_POOL_CREATE_FREE_DESCRIPTOR_SET_BIT;
    poolInfo.maxSets = kMaxPlanes;
    poolInfo.poolSizeCount = 1;
    poolInfo.pPoolSizes = &poolSize;
    if (vk_.vkCreateDescriptorPool(info_.device, &poolInfo, nullptr, &descriptorPool_) != VK_SUCCESS) {
        return false;
    }

    VkCommandPoolCreateInfo commandPoolInfo {VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO};
    commandPoolInfo.flags = VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT;
    commandPoolInfo.queueFamilyIndex = info_.queueFamily;
    if (vk_.vkCreateCommandPool(info_.device, &commandPoolInfo, nullptr, &commandPool_) != VK_SUCCESS) {
        return false;
    }
    VkCommandBufferAllocateInfo allocInfo {VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO};
    allocInfo.commandPool = commandPool_;
    allocInfo.level = VK_COMMAND_BUFFER_LEVEL_PRIMARY;
    allocInfo.commandBufferCount = 1;
    if (vk_.vkAllocateCommandBuffers(info_.device, &allocInfo, &commandBuffer_) != VK_SUCCESS) {
        return false;
    }
    VkFenceCreateInfo fenceInfo {VK_STRUCTURE_TYPE_FENCE_CREATE_INFO};
    fenceInfo.flags = VK_FENCE_CREATE_SIGNALED_BIT;
    if (vk_.vkCreateFence(info_.device, &fenceInfo, nullptr, &fence_) != VK_SUCCESS) {
        return false;
    }

    VkSemaphoreTypeCreateInfo timelineInfo {VK_STRUCTURE_TYPE_SEMAPHORE_TYPE_CREATE_INFO};
    timelineInfo.semaphoreType = VK_SEMAPHORE_TYPE_TIMELINE;
    timelineInfo.initialValue = 0;
    VkSemaphoreCreateInfo semaphoreInfo {VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO};
    semaphoreInfo.pNext = &timelineInfo;
    if (vk_.vkCreateSemaphore(info_.device, &semaphoreInfo, nullptr, &timeline_) != VK_SUCCESS) {
        return false;
    }

    ALOGI("Decoding %ux%u %s %s on the %s path", width_, height_, tenBit_ ? "10-bit" : "8-bit",
          chroma444_ ? "4:4:4" : "4:2:0", fragmentPath_ ? "fragment" : "compute");
    return true;
}

bool PyrowaveDecoder::createDecoder() {
    pyrowave_decoder_create_info decoderInfo {};
    decoderInfo.device = device_;
    decoderInfo.width = static_cast<int>(width_);
    decoderInfo.height = static_cast<int>(height_);
    decoderInfo.chroma = chroma444_ ? PYROWAVE_CHROMA_SUBSAMPLING_444 : PYROWAVE_CHROMA_SUBSAMPLING_420;
    decoderInfo.fragment_path = fragmentPath_;
    const pyrowave_result result = api.decoderCreate(&decoderInfo, &decoder_);
    if (result != PYROWAVE_SUCCESS) {
        ALOGE("pyrowave_decoder_create at %ux%u %s failed: %d", width_, height_, chroma444_ ? "4:4:4" : "4:2:0",
              result);
        decoder_ = nullptr;
        return false;
    }
    return true;
}

PyrowaveDecoder::GeometryEvent PyrowaveDecoder::takeGeometryEvent() {
    const GeometryEvent event = geometryEvent_;
    geometryEvent_ = GeometryEvent::None;
    return event;
}

namespace {
    // Frames in a row whose sequence headers must agree on a new size before the decoder is
    // remade, so one corrupt header can't do it
    constexpr uint32_t kGeometryConfirmFrames = 3;
}

bool PyrowaveDecoder::followGeometry(const PyroWaveFraming::StreamGeometry& header) {
    const uint32_t width = static_cast<uint32_t>(header.width);
    const uint32_t height = static_cast<uint32_t>(header.height);
    if (pendingFrames_ != 0 && width == pendingWidth_ && height == pendingHeight_ &&
            header.chroma444 == pendingChroma444_) {
        pendingFrames_++;
    }
    else {
        pendingWidth_ = width;
        pendingHeight_ = height;
        pendingChroma444_ = header.chroma444;
        pendingFrames_ = 1;
    }
    if (pendingFrames_ < kGeometryConfirmFrames) {
        return false;
    }
    pendingFrames_ = 0;

    char sizeText[32];
    snprintf(sizeText, sizeof(sizeText), "%ux%u", width, height);
    char negotiated[32];
    snprintf(negotiated, sizeof(negotiated), "%ux%u", negotiatedWidth_, negotiatedHeight_);

    // The sequence header's 14-bit fields already limit it to PyroWaveFraming::k_MaxExtent
    std::string unsupported;
    // The chroma was negotiated (and the renderer set up for it); a host that sends the other
    // one doesn't follow the protocol
    if (header.chroma444 != chroma444_) {
        unsupported = header.chroma444 ? "the host sends 4:4:4, but 4:2:0 was negotiated"
                                       : "the host sends 4:2:0, but 4:4:4 was negotiated";
    }
    else if (width > negotiatedWidth_ || height > negotiatedHeight_) {
        unsupported = std::string("the host sends ") + sizeText + ", larger than the negotiated " + negotiated;
    }
    else if (header.width <= 0 || header.height <= 0 || (!chroma444_ && ((width & 1) || (height & 1))) ||
             header.width > PyroWaveFraming::k_MaxExtent || header.height > PyroWaveFraming::k_MaxExtent) {
        unsupported = std::string("the host sends ") + sizeText + ", which PyroWave " +
                      (chroma444_ ? "4:4:4" : "4:2:0") + " can't decode";
    }
    if (unsupported.empty()) {
        // Waits for the GPU to be done with the old decoder's work
        api.decoderDestroy(decoder_);
        decoder_ = nullptr;
        width_ = width;
        height_ = height;
        if (!createDecoder()) {
            unsupported = std::string("the host sends ") + sizeText + " instead of the negotiated " + negotiated +
                          ", and the decoder couldn't be made at that size";
        }
    }
    if (!unsupported.empty()) {
        ALOGE("Can't follow the stream's size: %s", unsupported.c_str());
        geometryError_ = unsupported;
        geometryUnsupported_ = true;
        geometryEvent_ = GeometryEvent::Unsupported;
        return false;
    }

    // Planes of the old size are remade at the new one as they come free (see acquirePlanes())
    ALOGW("The host streams %s instead of the negotiated %s (a host resolution cap such as Sunshine's "
          "max_stream_resolution); decoding at the host's size and scaling to the window", sizeText, negotiated);
    loggedFailure_ = false;
    geometryEvent_ = GeometryEvent::Resized;
    return true;
}

PyrowaveDecoder::~PyrowaveDecoder() {
    // Waits for the GPU to be done with its own work
    if (decoder_) {
        api.decoderDestroy(decoder_);
    }
    for (auto& planes : planes_) {
        destroyPlanes(*planes);
    }
    planes_.clear();
    if (device_) {
        api.deviceDestroy(device_);
    }

    VkDevice device = info_.device;
    if (fence_) vk_.vkDestroyFence(device, fence_, nullptr);
    if (commandPool_) vk_.vkDestroyCommandPool(device, commandPool_, nullptr);
    if (timeline_) vk_.vkDestroySemaphore(device, timeline_, nullptr);
    if (descriptorPool_) vk_.vkDestroyDescriptorPool(device, descriptorPool_, nullptr);
    if (setLayout_) vk_.vkDestroyDescriptorSetLayout(device, setLayout_, nullptr);
    if (sampler_) vk_.vkDestroySampler(device, sampler_, nullptr);
}

PyrowavePlanes* PyrowaveDecoder::decode(const uint8_t* data, size_t size,
                                        const std::vector<PyroWaveFraming::Segment>& packets, size_t criticalPackets,
                                        uint64_t* readyValue) {
    if (geometryUnsupported_ || !decoder_) {
        return nullptr;
    }

    // LZ4 detail groups are only accepted where they were negotiated, which this client never does
    const auto parse = [&]() {
        const PyroWaveFraming::StreamGeometry geometry {static_cast<int>(width_), static_cast<int>(height_), chroma444_};
        return PyroWaveFraming::parse(data, size, packets, criticalPackets, geometry, parsed_, parseError_, false);
    };
    const bool partialInput = std::any_of(packets.begin(), packets.end(),
                                          [](const PyroWaveFraming::Segment& packet) { return packet.lost; });
    if (!parse()) {
        // A host may stream a smaller size than negotiated: follow it once frames agree on it
        if (!parsed_.geometryMismatch || !followGeometry(parsed_.announcedGeometry) || !decoder_ || !parse()) {
            if (partialInput) {
                partialDropped_++;
            }
            else if (!loggedFailure_ && !parsed_.geometryMismatch) {
                ALOGE("Invalid frame: %s", parseError_.c_str());
                loggedFailure_ = true;
            }
            return nullptr;
        }
    }
    pendingFrames_ = 0;

    // Each frame arrives on its own, so anything left from an earlier one is stale
    api.decoderClear(decoder_);
    for (const PyroWaveFraming::Span& span : parsed_.spans) {
        const uint8_t* base = span.expanded ? parsed_.expanded.data() : data;
        const pyrowave_result result = api.decoderPushPacket(decoder_, base + span.offset, span.size);
        if (result != PYROWAVE_SUCCESS) {
            if (!loggedFailure_) {
                ALOGE("Invalid frame (%d)", result);
                loggedFailure_ = true;
            }
            if (parsed_.partial) {
                partialDropped_++;
            }
            return nullptr;
        }
    }

    if (!parsed_.partial) {
        if (!api.decoderDecodeIsReady(decoder_, false)) {
            if (!loggedFailure_) {
                ALOGE("Frame is incomplete");
                loggedFailure_ = true;
            }
            return nullptr;
        }
    }
    else {
        // Missing blocks decode as zero (a little blur), which beats dropping the frame, as long
        // as the coarsest wavelet level arrived: the host protects it with parity and sends it
        // first, and the parser checks it, since PyroWave's own check can't tell a lost block
        // from an all-zero one that was never sent. That holds for a frame cut short at its
        // deadline too: dropping it would leave the frame before on screen for another frame,
        // worse than the late frame it was cut short to avoid.
        if (!parsed_.coarseLevelIntact ||
                !api.decoderDecodeIsReadyWithSideband(decoder_, true, 0, 0.0f, nullptr, 0)) {
            partialDropped_++;
            return nullptr;
        }
        partialDecoded_++;
    }

    PyrowavePlanes* planes = acquirePlanes();
    if (!planes) {
        return nullptr;
    }

    pyrowave_gpu_buffers buffers {};
    for (int i = 0; i < 3; i++) {
        pyrowave_image_view& view = buffers.planes[i];
        view.image = planes->images[i];
        view.width = planeWidth(i, planes->width);
        view.height = planeHeight(i, planes->height);
        view.image_format = format_;
        view.view_format = format_;
        view.aspect = VK_IMAGE_ASPECT_COLOR_BIT;
        view.swizzle = VK_COMPONENT_SWIZZLE_IDENTITY;
        view.layout = VK_IMAGE_LAYOUT_GENERAL;
    }

    // After the decode before it, which may have been into these planes
    pyrowave_gpu_sync_operation acquire {};
    if (lastValue_ != 0) {
        acquire.sync = {timeline_, lastValue_};
    }
    pyrowave_gpu_sync_operation release {};
    release.sync = {timeline_, lastValue_ + 1};

    const pyrowave_result result = api.decoderDecodeGpuBuffer(decoder_, &acquire, &release, &buffers);
    if (result != PYROWAVE_SUCCESS) {
        ALOGE("Decoding failed (%d)", result);
        this->release(planes);
        return nullptr;
    }

    *readyValue = ++lastValue_;

    // GPU time per decode, by stage, over the last interval
    const int64_t now = nowNs();
    if (lastStatsNs_ == 0) {
        lastStatsNs_ = now;
    }
    else if (now - lastStatsNs_ >= kStatsIntervalNs) {
        lastStatsNs_ = now;
        api.reportPerformanceStats(device_, &logStat, nullptr, true);
        if (partialDecoded_ != 0 || partialDropped_ != 0) {
            ALOGI("Partial frames (lost packets or cut short): %u decoded from what arrived, %u too incomplete to decode",
                  partialDecoded_, partialDropped_);
            partialDecoded_ = 0;
            partialDropped_ = 0;
        }
    }
    return planes;
}

void PyrowaveDecoder::release(PyrowavePlanes* planes) {
    std::lock_guard<std::mutex> lock(poolMutex_);
    planes->inUse = false;
}

namespace {
    // A run of frames that get no planes because they couldn't be made stops the stream once it
    // is this many frames and this long: a passing shortage clears up within a few frames, and
    // at a high frame rate 10 frames alone would be a very short squeeze
    constexpr uint32_t kPlaneFailureLimit = 10;
    constexpr int64_t kPlaneFailureMinNs = 1000000000;
}

void PyrowaveDecoder::notePlaneFailure() {
    const int64_t now = nowNs();
    if (planeFailures_++ == 0) {
        firstPlaneFailureNs_ = now;
    }
    if (!planesUnavailable_ && planeFailures_ >= kPlaneFailureLimit && now - firstPlaneFailureNs_ >= kPlaneFailureMinNs) {
        ALOGE("Planes couldn't be made for %u frames in a row over %lld ms (%ux%u, %s, %s)", planeFailures_,
              static_cast<long long>((now - firstPlaneFailureNs_) / 1000000), width_, height_,
              chroma444_ ? "4:4:4" : "4:2:0", tenBit_ ? "10-bit" : "8-bit");
        planesUnavailable_ = true;
    }
}

PyrowavePlanes* PyrowaveDecoder::acquirePlanes() {
    PyrowavePlanes* planes = nullptr;
    {
        std::lock_guard<std::mutex> lock(poolMutex_);
        for (auto& candidate : planes_) {
            if (!candidate->inUse) {
                candidate->inUse = true;
                planes = candidate.get();
                break;
            }
        }
        if (planes && planes->width == width_ && planes->height == height_) {
            planeFailures_ = 0;
            return planes;
        }
    }
    if (planes) {
        // Made before the stream changed size. Nothing reads them any more, so remake them.
        destroyPlanes(*planes);
        if (!createPlanes(*planes)) {
            destroyPlanes(*planes);
            notePlaneFailure();
            std::lock_guard<std::mutex> lock(poolMutex_);
            planes->inUse = false;
            return nullptr;
        }
        planeFailures_ = 0;
        return planes;
    }
    {
        std::lock_guard<std::mutex> lock(poolMutex_);
        if (planes_.size() >= kMaxPlanes) {
            ALOGW("Every plane set is held");
            return nullptr;
        }
        planes_.push_back(std::make_unique<PyrowavePlanes>());
        planes = planes_.back().get();
        planes->inUse = true;
    }

    // Only this thread adds planes, so they stay at the back while they're made
    if (!createPlanes(*planes)) {
        destroyPlanes(*planes);
        notePlaneFailure();
        std::lock_guard<std::mutex> lock(poolMutex_);
        planes_.pop_back();
        return nullptr;
    }
    planeFailures_ = 0;
    return planes;
}

bool PyrowaveDecoder::createPlanes(PyrowavePlanes& planes) {
    VkDevice device = info_.device;
    if (!fence_) {
        return false;
    }
    planes.width = width_;
    planes.height = height_;

    for (int i = 0; i < 3; i++) {
        VkImageCreateInfo imageInfo {VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO};
        imageInfo.imageType = VK_IMAGE_TYPE_2D;
        imageInfo.format = format_;
        imageInfo.extent = {planeWidth(i, width_), planeHeight(i, height_), 1};
        imageInfo.mipLevels = 1;
        imageInfo.arrayLayers = 1;
        imageInfo.samples = VK_SAMPLE_COUNT_1_BIT;
        imageInfo.tiling = VK_IMAGE_TILING_OPTIMAL;
        imageInfo.usage = usage_;
        imageInfo.sharingMode = VK_SHARING_MODE_EXCLUSIVE;
        imageInfo.initialLayout = VK_IMAGE_LAYOUT_UNDEFINED;
        if (vk_.vkCreateImage(device, &imageInfo, nullptr, &planes.images[i]) != VK_SUCCESS) {
            ALOGE("vkCreateImage failed");
            return false;
        }

        VkMemoryRequirements requirements {};
        vk_.vkGetImageMemoryRequirements(device, planes.images[i], &requirements);
        VkPhysicalDeviceMemoryProperties memoryProps {};
        vk_.vkGetPhysicalDeviceMemoryProperties(info_.physicalDevice, &memoryProps);
        uint32_t type = UINT32_MAX;
        for (uint32_t t = 0; t < memoryProps.memoryTypeCount; t++) {
            if ((requirements.memoryTypeBits & (1u << t)) &&
                    (memoryProps.memoryTypes[t].propertyFlags & VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT)) {
                type = t;
                break;
            }
        }
        if (type == UINT32_MAX) {
            ALOGE("No device local memory for the planes");
            return false;
        }

        VkMemoryAllocateInfo allocInfo {VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO};
        allocInfo.allocationSize = requirements.size;
        allocInfo.memoryTypeIndex = type;
        if (vk_.vkAllocateMemory(device, &allocInfo, nullptr, &planes.memory[i]) != VK_SUCCESS) {
            ALOGE("vkAllocateMemory failed for a plane");
            return false;
        }
        vk_.vkBindImageMemory(device, planes.images[i], planes.memory[i], 0);

        VkImageViewCreateInfo viewInfo {VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO};
        viewInfo.image = planes.images[i];
        viewInfo.viewType = VK_IMAGE_VIEW_TYPE_2D;
        viewInfo.format = format_;
        viewInfo.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
        if (vk_.vkCreateImageView(device, &viewInfo, nullptr, &planes.views[i]) != VK_SUCCESS) {
            ALOGE("vkCreateImageView failed for a plane");
            return false;
        }
    }

    VkDescriptorSetAllocateInfo setInfo {VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO};
    setInfo.descriptorPool = descriptorPool_;
    setInfo.descriptorSetCount = 1;
    setInfo.pSetLayouts = &setLayout_;
    if (vk_.vkAllocateDescriptorSets(device, &setInfo, &planes.descriptorSet) != VK_SUCCESS) {
        ALOGE("vkAllocateDescriptorSets failed for planes");
        planes.descriptorSet = VK_NULL_HANDLE;
        return false;
    }
    VkDescriptorImageInfo imageDescriptors[3] {};
    for (int i = 0; i < 3; i++) {
        imageDescriptors[i].imageView = planes.views[i];
        imageDescriptors[i].imageLayout = VK_IMAGE_LAYOUT_GENERAL;
    }
    VkWriteDescriptorSet write {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET};
    write.dstSet = planes.descriptorSet;
    write.dstBinding = 0;
    write.descriptorCount = 3;
    write.descriptorType = VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
    write.pImageInfo = imageDescriptors;
    vk_.vkUpdateDescriptorSets(device, 1, &write, 0, nullptr);

    // Into GENERAL, where the planes stay. The next decode waits for the value this signals.
    // The fence only guards the command buffer, which the last new planes may still be using.
    vk_.vkWaitForFences(device, 1, &fence_, VK_TRUE, UINT64_MAX);
    vk_.vkResetCommandBuffer(commandBuffer_, 0);
    VkCommandBufferBeginInfo beginInfo {VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO};
    beginInfo.flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
    vk_.vkBeginCommandBuffer(commandBuffer_, &beginInfo);
    VkImageMemoryBarrier barriers[3] {};
    for (int i = 0; i < 3; i++) {
        barriers[i].sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
        barriers[i].srcAccessMask = 0;
        barriers[i].dstAccessMask = VK_ACCESS_MEMORY_READ_BIT | VK_ACCESS_MEMORY_WRITE_BIT;
        barriers[i].oldLayout = VK_IMAGE_LAYOUT_UNDEFINED;
        barriers[i].newLayout = VK_IMAGE_LAYOUT_GENERAL;
        barriers[i].srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
        barriers[i].dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
        barriers[i].image = planes.images[i];
        barriers[i].subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
    }
    vk_.vkCmdPipelineBarrier(commandBuffer_, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,
                             0, 0, nullptr, 0, nullptr, 3, barriers);
    vk_.vkEndCommandBuffer(commandBuffer_);

    const uint64_t waitValue = lastValue_;
    const uint64_t signalValue = lastValue_ + 1;
    const VkPipelineStageFlags waitStage = VK_PIPELINE_STAGE_ALL_COMMANDS_BIT;
    VkTimelineSemaphoreSubmitInfo timelineInfo {VK_STRUCTURE_TYPE_TIMELINE_SEMAPHORE_SUBMIT_INFO};
    timelineInfo.waitSemaphoreValueCount = waitValue != 0 ? 1 : 0;
    timelineInfo.pWaitSemaphoreValues = &waitValue;
    timelineInfo.signalSemaphoreValueCount = 1;
    timelineInfo.pSignalSemaphoreValues = &signalValue;
    VkSubmitInfo submit {VK_STRUCTURE_TYPE_SUBMIT_INFO};
    submit.pNext = &timelineInfo;
    submit.waitSemaphoreCount = waitValue != 0 ? 1 : 0;
    submit.pWaitSemaphores = &timeline_;
    submit.pWaitDstStageMask = &waitStage;
    submit.commandBufferCount = 1;
    submit.pCommandBuffers = &commandBuffer_;
    submit.signalSemaphoreCount = 1;
    submit.pSignalSemaphores = &timeline_;

    vk_.vkResetFences(device, 1, &fence_);
    VkResult result;
    {
        std::lock_guard<std::mutex> lock(*info_.queueMutex);
        result = vk_.vkQueueSubmit(info_.queue, 1, &submit, fence_);
    }
    if (result != VK_SUCCESS) {
        ALOGE("vkQueueSubmit failed for a plane transition: %d", result);
        // Nothing will signal the fence now, so start over with a signaled one
        vk_.vkDestroyFence(device, fence_, nullptr);
        VkFenceCreateInfo fenceInfo {VK_STRUCTURE_TYPE_FENCE_CREATE_INFO};
        fenceInfo.flags = VK_FENCE_CREATE_SIGNALED_BIT;
        if (vk_.vkCreateFence(device, &fenceInfo, nullptr, &fence_) != VK_SUCCESS) {
            fence_ = VK_NULL_HANDLE;
        }
        return false;
    }
    lastValue_ = signalValue;
    return true;
}

void PyrowaveDecoder::destroyPlanes(PyrowavePlanes& planes) {
    VkDevice device = info_.device;
    if (planes.descriptorSet) vk_.vkFreeDescriptorSets(device, descriptorPool_, 1, &planes.descriptorSet);
    for (int i = 0; i < 3; i++) {
        if (planes.views[i]) vk_.vkDestroyImageView(device, planes.views[i], nullptr);
        if (planes.images[i]) vk_.vkDestroyImage(device, planes.images[i], nullptr);
        if (planes.memory[i]) vk_.vkFreeMemory(device, planes.memory[i], nullptr);
    }
    // Whoever holds them still does
    const bool inUse = planes.inUse;
    planes = PyrowavePlanes {};
    planes.inUse = inUse;
}

}  // namespace vkr
