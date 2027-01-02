package dev.uranium.client.metal;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.commands.GpuQueryPool;
import com.mojang.renderpearl.api.device.DeviceFeatures;
import com.mojang.renderpearl.api.device.DeviceInfo;
import com.mojang.renderpearl.api.device.DeviceLimits;
import com.mojang.renderpearl.api.device.DeviceType;
import com.mojang.renderpearl.api.device.HintsAndWorkarounds;
import com.mojang.renderpearl.api.pipeline.CompareOp;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.StencilTest;
import com.mojang.renderpearl.api.textures.AddressMode;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.api.BackendRenderPipeline;
import com.mojang.renderpearl.backend.api.CommandEncoderBackend;
import com.mojang.renderpearl.backend.api.GpuDeviceBackend;
import com.mojang.renderpearl.backend.api.GpuSurfaceBackend;
import dev.uranium.client.vulkan.VulkanAccess;
import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryUtil;

final class MetalDevice implements GpuDeviceBackend {
   private static final long NAME = Objc.selector("name");
   private static final long MAX_BUFFER = Objc.selector("maxBufferLength");
   private static final long WORKING_SET = Objc.selector("recommendedMaxWorkingSetSize");
   private static final long ALLOCATED = Objc.selector("currentAllocatedSize");
   private static final long DEPTH_DESCRIPTOR = Objc.type("MTLDepthStencilDescriptor");
   private static final long STENCIL_DESCRIPTOR = Objc.type("MTLStencilDescriptor");
   private static final long SET_COMPARE = Objc.selector("setDepthCompareFunction:");
   private static final long SET_WRITE = Objc.selector("setDepthWriteEnabled:");
   private static final long SET_FRONT = Objc.selector("setFrontFaceStencil:");
   private static final long SET_BACK = Objc.selector("setBackFaceStencil:");
   private static final long SET_STENCIL_COMPARE = Objc.selector("setStencilCompareFunction:");
   private static final long SET_STENCIL_FAIL = Objc.selector("setStencilFailureOperation:");
   private static final long SET_DEPTH_FAIL = Objc.selector("setDepthFailureOperation:");
   private static final long SET_PASS = Objc.selector("setDepthStencilPassOperation:");
   private static final long SET_READ_MASK = Objc.selector("setReadMask:");
   private static final long SET_WRITE_MASK = Objc.selector("setWriteMask:");
   private static final long NEW_DEPTH_STENCIL = Objc.selector("newDepthStencilStateWithDescriptor:");
   // Apple's feature set tables, for every M chip
   private static final int ANISOTROPY = 16;
   private static final int UNIFORM_ALIGNMENT = 32;
   private static final int TEXTURE_SIZE = 16384;
   private static final int TEXELS = 64 * 1024 * 1024;
   private final long handle;
   private final boolean debug;
   private final DeviceInfo info;
   private final MetalCommandEncoder encoder;
   private final MetalAreas areas;
   private final Map<DepthStencilState, Long> depthStencils = new HashMap<>();

   MetalDevice(long handle, boolean debug) {
      this.handle = handle;
      this.debug = debug;
      this.info = new DeviceInfo(
         Objc.text(Objc.send(handle, NAME)),
         "Apple",
         "macOS " + System.getProperty("os.version"),
         true,
         MetalBackend.NAME,
         1.0F,
         new DeviceLimits(ANISOTROPY, UNIFORM_ALIGNMENT, TEXTURE_SIZE, Objc.send(handle, MAX_BUFFER), Integer.MAX_VALUE, Integer.MAX_VALUE, TEXELS),
         new DeviceFeatures(false, true, true, true, false, true, true, true, true),
         Set.of(),
         // the game's own answer for Apple's cards on Vulkan
         new HintsAndWorkarounds(false, false, true, false),
         DeviceType.INTEGRATED
      );
      this.encoder = new MetalCommandEncoder(this);
      this.areas = new MetalAreas(this);
   }

   long handle() {
      return this.handle;
   }

   MetalCommandEncoder encoder() {
      return this.encoder;
   }

   long workingSet() {
      return Objc.send(this.handle, WORKING_SET);
   }

   long allocated() {
      return Objc.send(this.handle, ALLOCATED);
   }

   MetalAreas areas() {
      return this.areas;
   }

   /** Kept until the end, there are only a few different ones. Null: nothing is tested or written. */
   synchronized long depthStencil(@Nullable DepthStencilState state) {
      return this.depthStencils.computeIfAbsent(state == null ? new DepthStencilState(CompareOp.ALWAYS_PASS, false) : state, this::create);
   }

   private long create(DepthStencilState state) {
      long descriptor = Objc.create(DEPTH_DESCRIPTOR);

      try {
         Objc.send(descriptor, SET_COMPARE, MetalConst.compare(state.depthTest()));
         Objc.send(descriptor, SET_WRITE, state.writeDepth() ? 1L : 0L);
         if (state.stencilTest() != null) {
            setFace(descriptor, SET_FRONT, state.stencilTest().front());
            setFace(descriptor, SET_BACK, state.stencilTest().back());
         }

         return Objc.send(this.handle, NEW_DEPTH_STENCIL, descriptor);
      } finally {
         Objc.release(descriptor);
      }
   }

   private static void setFace(long descriptor, long which, StencilTest.PerFace face) {
      long stencil = Objc.create(STENCIL_DESCRIPTOR);
      Objc.send(stencil, SET_STENCIL_COMPARE, MetalConst.compare(face.compare()));
      Objc.send(stencil, SET_STENCIL_FAIL, MetalConst.stencil(face.fail()));
      Objc.send(stencil, SET_DEPTH_FAIL, MetalConst.stencil(face.depthFail()));
      Objc.send(stencil, SET_PASS, MetalConst.stencil(face.pass()));
      Objc.send(stencil, SET_READ_MASK, face.compareMask() & 0xFF);
      Objc.send(stencil, SET_WRITE_MASK, face.writeMask() & 0xFF);
      Objc.send(descriptor, which, stencil);
      Objc.release(stencil);
   }

   @Override
   public GpuSurfaceBackend createSurface(long windowHandle, BooleanSupplier isIconified, boolean dxgi) {
      return new MetalSurface(this, windowHandle);
   }

   @Override
   public CommandEncoderBackend createCommandEncoder() {
      return this.encoder;
   }

   @Override
   public GpuSampler createSampler(
      AddressMode addressModeU, AddressMode addressModeV, FilterMode minFilter, FilterMode magFilter, int maxAnisotropy, OptionalDouble maxLod
   ) {
      return new MetalGpuSampler(this, addressModeU, addressModeV, minFilter, magFilter, maxAnisotropy, maxLod);
   }

   @Override
   public GpuTexture createTexture(
      @Nullable String label, @GpuTexture.Usage int usage, GpuFormat format, int width, int height, int depthOrLayers, int mipLevels
   ) {
      return new MetalGpuTexture(this, usage, this.debug && label != null ? label : "", format, width, height, depthOrLayers, mipLevels);
   }

   @Override
   public GpuTextureView createTextureView(GpuTexture texture, int baseMipLevel, int mipLevels) {
      return new MetalGpuTextureView(this, (MetalGpuTexture)texture, baseMipLevel, mipLevels);
   }

   @Override
   public GpuBuffer createBuffer(@Nullable Supplier<String> label, @GpuBuffer.Usage int usage, long size) {
      return this.buffer(label, usage, size);
   }

   private MetalGpuBuffer buffer(@Nullable Supplier<String> label, @GpuBuffer.Usage int usage, long size) {
      MetalGpuBuffer result = new MetalGpuBuffer(this, usage, size);
      if (this.debug && label != null) {
         Objc.label(result.handle(), label.get());
      }

      return result;
   }

   /** Nobody can know a new buffer yet, so its content is written straight into it. */
   @Override
   public GpuBuffer createBuffer(@Nullable Supplier<String> label, @GpuBuffer.Usage int usage, ByteBuffer data) {
      MetalGpuBuffer result = this.buffer(label, usage | GpuBuffer.USAGE_COPY_DST, data.remaining());
      MemoryUtil.memCopy(MemoryUtil.memAddress(data), result.address(), data.remaining());
      return result;
   }

   /** Metal tells its own checks to the log of the game, see {@link MetalBackend}. */
   @Override
   public List<String> getLastDebugMessages() {
      return List.of();
   }

   @Override
   public boolean isDebuggingEnabled() {
      return this.debug;
   }

   @Override
   public BackendRenderPipeline.Pending compilePipeline(CompiledRenderPipeline.CreateInfo pipelineCreateInfo) {
      return MetalRenderPipeline.compile(this, pipelineCreateInfo);
   }

   @Override
   public GpuQueryPool createTimestampQueryPool(int size) {
      return new MetalQueryPool(size);
   }

   /** Metal and Java count from the same moment on. */
   @Override
   public long getTimestampCalibrationOffset() {
      return 0L;
   }

   @Override
   public DeviceInfo getDeviceInfo() {
      return this.info;
   }

   @Override
   public void close() {
      VulkanAccess.closing();
      this.encoder.close();
      MetalComputePipeline.forgetAll();
      this.areas.close();
      this.depthStencils.values().forEach(Objc::release);
      this.depthStencils.clear();
      Objc.release(this.handle);
   }
}
