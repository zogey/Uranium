package dev.uranium.client.distant;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.device.DeviceFeatures;
import com.mojang.renderpearl.api.device.DeviceInfo;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import java.nio.IntBuffer;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryUtil;

/** Runs of quads that are drawn with one call. */
final class LandDraws implements AutoCloseable {
	/** First quad and number of quads, one after the other. */
	private final IntArrayList runs = new IntArrayList();
	private int most;
	private int quads;
	private IntBuffer numbers = MemoryUtil.memAllocInt(3 * 256);

	void clear() {
		this.runs.clear();
		this.most = 0;
		this.quads = 0;
	}

	void add(int first, int count) {
		if (count > 0) {
			this.runs.add(first);
			this.runs.add(count);
			this.most = Math.max(this.most, count);
			this.quads += count;
		}
	}

	/** The most quads in one run. */
	int most() {
		return this.most;
	}

	int count() {
		return this.runs.size() / 2;
	}

	int quads() {
		return this.quads;
	}

	/** Graphics cards want the same numbers in a different order. One that knows neither gets them one by one. */
	void draw(RenderPass pass) {
		DeviceInfo device = RenderSystem.getDevice().getDeviceInfo();
		DeviceFeatures features = device.features();
		int count = this.count();
		if (features.multiDrawDirectInterleaved()) {
			IntBuffer all = this.room(3 * count);
			for (int i = 0; i < count; i++) {
				all.put(3 * i, 0).put(3 * i + 1, 6 * this.runs.getInt(2 * i + 1)).put(3 * i + 2, 4 * this.runs.getInt(2 * i));
			}

			int limit = device.limits().maxMultiDrawDirectInterleavedDrawCount();
			for (int from = 0; from < count; from += limit) {
				int part = Math.min(limit, count - from);
				pass.multiDrawIndexed(all.slice(3 * from, 3 * part), 1, 0, part);
			}
		} else if (features.multiDrawDirectSeparate()) {
			IntBuffer all = this.room(2 * count);
			for (int i = 0; i < count; i++) {
				all.put(i, 6 * this.runs.getInt(2 * i + 1)).put(count + i, 4 * this.runs.getInt(2 * i));
			}

			PointerBuffer starts = MemoryUtil.memCallocPointer(count);
			pass.multiDrawIndexed(starts, all.slice(0, count), all.slice(count, count), count);
			MemoryUtil.memFree(starts);
		} else {
			for (int i = 0; i < count; i++) {
				pass.drawIndexed(6 * this.runs.getInt(2 * i + 1), 1, 0, 4 * this.runs.getInt(2 * i), 0);
			}
		}
	}

	private IntBuffer room(int size) {
		if (this.numbers.capacity() < size) {
			MemoryUtil.memFree(this.numbers);
			this.numbers = MemoryUtil.memAllocInt(Math.max(size, 2 * this.numbers.capacity()));
		}

		return this.numbers.clear();
	}

	@Override
	public void close() {
		MemoryUtil.memFree(this.numbers);
	}
}
