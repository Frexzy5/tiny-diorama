package dev.tinydiorama;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.UUID;

/** Uses the encoder that is part of Windows (Media Foundation). Its objects are called through their function tables. */
final class WindowsVideoWriter implements VideoWriter {
	private static final int MF_VERSION = 0x00020070;
	private static final int COINIT_MULTITHREADED = 0;

	private static final String MAJOR_TYPE = "48eba18e-f8c9-4687-bf11-0a74c9f96a8f";
	private static final String SUBTYPE = "f7e34c9a-42e8-4714-b74b-cb29d72c35e5";
	private static final String AVG_BITRATE = "20332624-fb0d-4d9e-bd0d-cbf6786c102e";
	private static final String INTERLACE_MODE = "e2724bb8-e676-4806-b4b2-a8d6efb44ccd";
	private static final String FRAME_SIZE = "1652c33d-d6b2-4012-b834-72030849a37d";
	private static final String FRAME_RATE = "c459a2e8-3d2c-4e44-b132-fee5156c7bb0";
	private static final String PIXEL_ASPECT_RATIO = "c6376a1e-8d0a-4027-be45-6d9a0ad39bb6";
	private static final String PROFILE = "ad76a80b-2d5c-4e0b-b375-64e520137036";
	private static final String YUV_MATRIX = "3e23d450-2c75-4d25-a00e-b91670d12327";
	private static final String NOMINAL_RANGE = "c21b8ee5-b956-4071-8daf-325edf5cab11";
	private static final String PRIMARIES = "dbfbe4d7-0740-4ee0-8192-850ab0e21935";
	private static final String TRANSFER = "5fb0fce9-be5c-4935-a811-ec838f8eed93";
	private static final String VIDEO = "73646976-0000-0010-8000-00aa00389b71";
	private static final String H264 = "34363248-0000-0010-8000-00aa00389b71";
	private static final String NV12 = "3231564e-0000-0010-8000-00aa00389b71";

	// Positions in the function tables.
	private static final int RELEASE = 2;
	private static final int SET_UINT32 = 21;
	private static final int SET_UINT64 = 22;
	private static final int SET_GUID = 24;
	private static final int SAMPLE_SET_TIME = 36;
	private static final int SAMPLE_SET_DURATION = 38;
	private static final int SAMPLE_ADD_BUFFER = 42;
	private static final int BUFFER_LOCK = 3;
	private static final int BUFFER_UNLOCK = 4;
	private static final int BUFFER_SET_LENGTH = 6;
	private static final int WRITER_ADD_STREAM = 3;
	private static final int WRITER_SET_INPUT = 4;
	private static final int WRITER_BEGIN = 5;
	private static final int WRITER_WRITE = 6;
	private static final int WRITER_FINALIZE = 11;

	private final Linker linker = Linker.nativeLinker();
	private final Arena arena = Arena.ofConfined();
	private final SymbolLookup ole;
	private final SymbolLookup platform;
	private final SymbolLookup readWrite;
	private boolean comStarted;
	private boolean started;
	private MemorySegment writer = MemorySegment.NULL;
	private int stream;
	private long frame;

	WindowsVideoWriter(Path file, int width, int height) throws IOException {
		this.ole = SymbolLookup.libraryLookup("ole32", this.arena);
		this.platform = SymbolLookup.libraryLookup("mfplat", this.arena);
		this.readWrite = SymbolLookup.libraryLookup("mfreadwrite", this.arena);
		try {
			// May say that the thread is set up already, which is fine too.
			this.comStarted = this.function(this.ole, "CoInitializeEx", MemorySegment.NULL, COINIT_MULTITHREADED) >= 0;
			check(this.function(this.platform, "MFStartup", MF_VERSION, 0), "start");
			this.started = true;

			MemorySegment out = this.arena.allocate(ValueLayout.ADDRESS);
			MemorySegment name = this.arena.allocateFrom(file.toAbsolutePath().toString(), StandardCharsets.UTF_16LE);
			check(this.function(this.readWrite, "MFCreateSinkWriterFromURL", name, MemorySegment.NULL, MemorySegment.NULL, out), "create the file");
			this.writer = out.get(ValueLayout.ADDRESS, 0);

			MemorySegment encoded = this.mediaType(H264, width, height);
			MemorySegment raw = MemorySegment.NULL;
			try {
				raw = this.mediaType(NV12, width, height);
				this.set(encoded, AVG_BITRATE, BITS_PER_SECOND);
				this.set(encoded, PROFILE, 100);
				MemorySegment index = this.arena.allocate(ValueLayout.JAVA_INT);
				check(this.call(this.writer, WRITER_ADD_STREAM, encoded, index), "add the stream");
				this.stream = index.get(ValueLayout.JAVA_INT, 0);
				check(this.call(this.writer, WRITER_SET_INPUT, this.stream, raw, MemorySegment.NULL), "set the input");
			} finally {
				this.release(encoded);
				this.release(raw);
			}
			check(this.call(this.writer, WRITER_BEGIN), "begin");
		} catch (IOException | RuntimeException e) {
			this.close();
			throw e;
		}
	}

	private MemorySegment mediaType(String subtype, int width, int height) throws IOException {
		MemorySegment out = this.arena.allocate(ValueLayout.ADDRESS);
		check(this.function(this.platform, "MFCreateMediaType", out), "create a type");
		MemorySegment type = out.get(ValueLayout.ADDRESS, 0);
		check(this.call(type, SET_GUID, this.guid(MAJOR_TYPE), this.guid(VIDEO)), "set the type");
		check(this.call(type, SET_GUID, this.guid(SUBTYPE), this.guid(subtype)), "set the type");
		this.set(type, INTERLACE_MODE, 2);
		this.set(type, YUV_MATRIX, 1);
		this.set(type, NOMINAL_RANGE, 2);
		this.set(type, PRIMARIES, 2);
		this.set(type, TRANSFER, 5);
		this.set(type, FRAME_SIZE, (long)width << 32 | height);
		this.set(type, FRAME_RATE, (long)VideoRecorder.FPS << 32 | 1L);
		this.set(type, PIXEL_ASPECT_RATIO, 1L << 32 | 1L);
		return type;
	}

	private void set(MemorySegment type, String key, int value) throws IOException {
		check(this.call(type, SET_UINT32, this.guid(key), value), "set a value");
	}

	private void set(MemorySegment type, String key, long value) throws IOException {
		check(this.call(type, SET_UINT64, this.guid(key), value), "set a value");
	}

	private MemorySegment guid(String text) {
		UUID id = UUID.fromString(text);
		MemorySegment guid = this.arena.allocate(16, 4);
		guid.set(ValueLayout.JAVA_INT, 0, (int)(id.getMostSignificantBits() >>> 32));
		guid.set(ValueLayout.JAVA_SHORT, 4, (short)(id.getMostSignificantBits() >>> 16));
		guid.set(ValueLayout.JAVA_SHORT, 6, (short)id.getMostSignificantBits());
		for (int i = 0; i < 8; i++) {
			guid.set(ValueLayout.JAVA_BYTE, 8 + i, (byte)(id.getLeastSignificantBits() >>> 56 - 8 * i));
		}
		return guid;
	}

	@Override
	public void add(byte[] planes) throws IOException {
		MemorySegment buffer = MemorySegment.NULL;
		MemorySegment sample = MemorySegment.NULL;
		try (Arena local = Arena.ofConfined()) {
			MemorySegment out = local.allocate(ValueLayout.ADDRESS);
			try {
				check(this.function(this.platform, "MFCreateMemoryBuffer", planes.length, out), "create a buffer");
				buffer = out.get(ValueLayout.ADDRESS, 0);
				check(this.call(buffer, BUFFER_LOCK, out, MemorySegment.NULL, MemorySegment.NULL), "lock a buffer");
				MemorySegment.copy(planes, 0, out.get(ValueLayout.ADDRESS, 0).reinterpret(planes.length), ValueLayout.JAVA_BYTE, 0, planes.length);
				check(this.call(buffer, BUFFER_UNLOCK), "unlock a buffer");
				check(this.call(buffer, BUFFER_SET_LENGTH, planes.length), "fill a buffer");
				check(this.function(this.platform, "MFCreateSample", out), "create a frame");
				sample = out.get(ValueLayout.ADDRESS, 0);
				check(this.call(sample, SAMPLE_ADD_BUFFER, buffer), "fill a frame");
				// In units of 100 nanoseconds.
				long time = this.frame * 10_000_000L / VideoRecorder.FPS;
				this.frame++;
				check(this.call(sample, SAMPLE_SET_TIME, time), "set the time");
				check(this.call(sample, SAMPLE_SET_DURATION, this.frame * 10_000_000L / VideoRecorder.FPS - time), "set the duration");
				check(this.call(this.writer, WRITER_WRITE, this.stream, sample), "write a frame");
			} finally {
				this.release(sample);
				this.release(buffer);
			}
		}
	}

	@Override
	public void finish() throws IOException {
		check(this.call(this.writer, WRITER_FINALIZE), "finish the file");
	}

	@Override
	public void close() {
		this.release(this.writer);
		this.writer = MemorySegment.NULL;
		if (this.started) {
			this.function(this.platform, "MFShutdown");
			this.started = false;
		}
		if (this.comStarted) {
			this.invoke(this.ole.find("CoUninitialize").orElseThrow(), false);
			this.comStarted = false;
		}
		this.arena.close();
	}

	private void release(MemorySegment object) {
		if (object.address() != 0L) {
			this.call(object, RELEASE);
		}
	}

	private static void check(int result, String what) throws IOException {
		if (result < 0) {
			throw new IOException("Windows could not " + what + ": 0x" + Integer.toHexString(result));
		}
	}

	private int function(SymbolLookup library, String name, Object... args) {
		return this.invoke(library.find(name).orElseThrow(() -> new IllegalStateException(name + " is missing")), true, args);
	}

	/** Calls a function of a COM object, which gets the object itself first. */
	private int call(MemorySegment object, int index, Object... args) {
		MemorySegment table = object.reinterpret(ValueLayout.ADDRESS.byteSize()).get(ValueLayout.ADDRESS, 0);
		MemorySegment function = table.reinterpret((index + 1) * ValueLayout.ADDRESS.byteSize()).getAtIndex(ValueLayout.ADDRESS, index);
		Object[] all = new Object[args.length + 1];
		all[0] = object;
		System.arraycopy(args, 0, all, 1, args.length);
		return this.invoke(function, true, all);
	}

	private int invoke(MemorySegment function, boolean result, Object... args) {
		MemoryLayout[] layouts = new MemoryLayout[args.length];
		for (int i = 0; i < args.length; i++) {
			layouts[i] = args[i] instanceof Integer ? ValueLayout.JAVA_INT : args[i] instanceof Long ? ValueLayout.JAVA_LONG : ValueLayout.ADDRESS;
		}
		FunctionDescriptor type = result ? FunctionDescriptor.of(ValueLayout.JAVA_INT, layouts) : FunctionDescriptor.ofVoid(layouts);
		MethodHandle handle = this.linker.downcallHandle(function, type);
		try {
			Object value = handle.invokeWithArguments(args);
			return result ? (int)value : 0;
		} catch (Throwable e) {
			throw new IllegalStateException("Calling Windows failed", e);
		}
	}
}
