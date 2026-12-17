package dev.sandpaper.core;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.util.Arrays;
final class WindowsCores implements RenderCoreGuard.Cores, RenderCoreGuard.EfficiencyClasses {
    private static final int OFFSET_SIZE = 0;
    private static final int OFFSET_TYPE = 4;
    private static final int OFFSET_ID = 8;
    private static final int OFFSET_GROUP = 12;
    private static final int OFFSET_LOGICAL = 14;
    private static final int OFFSET_CORE = 15;
    private static final int OFFSET_EFFICIENCY = 18;
    private static final int MIN_ENTRY_BYTES = 16;
    private static final int MIN_EFFICIENCY_BYTES = 19;
    private static final long STRUCT_ALIGNMENT = 8L;
    private static final int GROUP_STRIDE = 64;

    record CpuSetTable(int[] coreOfProcessor, int[] cpuSetIdOfProcessor, int[] efficiencyClassOfProcessor) {
    }

    private final MethodHandle currentProcessor;
    private final MethodHandle currentProcessorEx;
    private final MemorySegment thread;
    private final MemorySegment process;
    private final MethodHandle setSelectedCpuSets;
    private final MethodHandle getProcessDefaultCpuSets;
    private final int[] coreOfProcessor;
    private final int[] cpuSetIdOfProcessor;
    private final int[] efficiencyClassOfProcessor;
    // Precomputed at construction; a mid-run process-default change is not followed.
    private final boolean[] allowedByProcessDefault;
    private final ThreadLocal<MemorySegment> scratch;

    WindowsCores() throws Throwable {
        Linker linker = Linker.nativeLinker();
        SymbolLookup kernel32 = SymbolLookup.libraryLookup("kernel32", Arena.global());
        currentProcessor = downcall(linker, kernel32, "GetCurrentProcessorNumber",
                FunctionDescriptor.of(ValueLayout.JAVA_INT));
        currentProcessorEx = kernel32.find("GetCurrentProcessorNumberEx")
                .map(sym -> linker.downcallHandle(sym, FunctionDescriptor.ofVoid(ValueLayout.ADDRESS)))
                .orElse(null);
        MethodHandle currentThread = downcall(linker, kernel32, "GetCurrentThread",
                FunctionDescriptor.of(ValueLayout.ADDRESS));
        MethodHandle currentProcess = downcall(linker, kernel32, "GetCurrentProcess",
                FunctionDescriptor.of(ValueLayout.ADDRESS));
        setSelectedCpuSets = downcall(linker, kernel32, "SetThreadSelectedCpuSets",
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                        ValueLayout.JAVA_INT));
        getProcessDefaultCpuSets = downcall(linker, kernel32, "GetProcessDefaultCpuSets",
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                        ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
        MethodHandle getInformation = downcall(linker, kernel32, "GetSystemCpuSetInformation",
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT,
                        ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_INT));

        // Windows interprets the thread pseudo-handle on the calling thread.
        process = (MemorySegment) currentProcess.invokeExact();
        thread = (MemorySegment) currentThread.invokeExact();
        CpuSetTable table;
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment length = arena.allocate(ValueLayout.JAVA_INT);
            int ignored = (int) getInformation.invokeExact(MemorySegment.NULL, 0, length, process, 0);
            int bytes = length.get(ValueLayout.JAVA_INT, 0);
            if (bytes < MIN_ENTRY_BYTES) {
                throw new IllegalStateException("no CPU set information (" + bytes + " bytes)");
            }
            MemorySegment buffer = arena.allocate(bytes, STRUCT_ALIGNMENT);
            int ok = (int) getInformation.invokeExact(buffer, bytes, length, process, 0);
            if (ok == 0) {
                throw new IllegalStateException("GetSystemCpuSetInformation failed");
            }
            int used = length.get(ValueLayout.JAVA_INT, 0);
            if (used < MIN_ENTRY_BYTES || used > bytes) {
                throw new IllegalStateException("CPU set information of " + used + " bytes in a buffer of " + bytes);
            }
            table = parseCpuSetInformation(buffer, used);
        }
        coreOfProcessor = table.coreOfProcessor();
        cpuSetIdOfProcessor = table.cpuSetIdOfProcessor();
        efficiencyClassOfProcessor = table.efficiencyClassOfProcessor();
        int[] defaults = readProcessDefaults();
        allowedByProcessDefault = buildAllowedByProcessDefault(coreOfProcessor, cpuSetIdOfProcessor, defaults);
        int processors = cpuSetIdOfProcessor.length;
        scratch = ThreadLocal.withInitial(() -> Arena.ofAuto().allocate(ValueLayout.JAVA_INT, Math.max(1, processors)));
    }

    WindowsCores(MemorySegment thread, MethodHandle currentProcessor, MethodHandle currentProcessorEx,
                 MethodHandle setSelectedCpuSets, CpuSetTable table, int[] defaultCpuSetIds) {
        this.currentProcessor = currentProcessor;
        this.currentProcessorEx = currentProcessorEx;
        this.thread = thread;
        this.process = MemorySegment.NULL;
        this.setSelectedCpuSets = setSelectedCpuSets;
        this.getProcessDefaultCpuSets = null;
        this.coreOfProcessor = table.coreOfProcessor().clone();
        this.cpuSetIdOfProcessor = table.cpuSetIdOfProcessor().clone();
        this.efficiencyClassOfProcessor = table.efficiencyClassOfProcessor().clone();
        this.allowedByProcessDefault = buildAllowedByProcessDefault(
                this.coreOfProcessor, this.cpuSetIdOfProcessor, defaultCpuSetIds);
        int processors = this.cpuSetIdOfProcessor.length;
        this.scratch = ThreadLocal.withInitial(() -> Arena.ofAuto().allocate(ValueLayout.JAVA_INT, Math.max(1, processors)));
    }

    static CpuSetTable parseCpuSetInformation(MemorySegment buffer, int used) {
        int highest = -1;
        for (int at = 0; at + MIN_ENTRY_BYTES <= used; ) {
            int size = buffer.get(ValueLayout.JAVA_INT, at + OFFSET_SIZE);
            if (size < MIN_ENTRY_BYTES || size > used - at) {
                throw new IllegalStateException("bad CPU set entry size " + size);
            }
            if (buffer.get(ValueLayout.JAVA_INT, at + OFFSET_TYPE) == 0) {
                int group = Short.toUnsignedInt(buffer.get(ValueLayout.JAVA_SHORT, at + OFFSET_GROUP));
                int logical = buffer.get(ValueLayout.JAVA_BYTE, at + OFFSET_LOGICAL) & 0xFF;
                if (logical >= GROUP_STRIDE) {
                    throw new IllegalStateException("logical processor index exceeds group stride: " + logical);
                }
                highest = Math.max(highest, group * GROUP_STRIDE + logical);
            }
            at += size;
        }
        if (highest < 0) {
            throw new IllegalStateException("no logical processors in CPU set information");
        }
        int[] cores = new int[highest + 1];
        int[] ids = new int[highest + 1];
        int[] efficiencies = new int[highest + 1];
        Arrays.fill(cores, -1);
        for (int at = 0; at + MIN_ENTRY_BYTES <= used; ) {
            int size = buffer.get(ValueLayout.JAVA_INT, at + OFFSET_SIZE);
            if (buffer.get(ValueLayout.JAVA_INT, at + OFFSET_TYPE) == 0) {
                int group = Short.toUnsignedInt(buffer.get(ValueLayout.JAVA_SHORT, at + OFFSET_GROUP));
                int logical = buffer.get(ValueLayout.JAVA_BYTE, at + OFFSET_LOGICAL) & 0xFF;
                int flat = group * GROUP_STRIDE + logical;
                int coreIndex = buffer.get(ValueLayout.JAVA_BYTE, at + OFFSET_CORE) & 0xFF;
                cores[flat] = (group << 8) | coreIndex;
                ids[flat] = buffer.get(ValueLayout.JAVA_INT, at + OFFSET_ID);
                efficiencies[flat] = size >= MIN_EFFICIENCY_BYTES
                        ? buffer.get(ValueLayout.JAVA_BYTE, at + OFFSET_EFFICIENCY) & 0xFF : 0;
            }
            at += size;
        }
        return new CpuSetTable(cores, ids, efficiencies);
    }

    private static boolean[] buildAllowedByProcessDefault(int[] coreOfProcessor, int[] cpuSetIdOfProcessor,
                                                            int[] defaultCpuSetIds) {
        if (defaultCpuSetIds == null || defaultCpuSetIds.length == 0) {
            return null;
        }
        boolean[] allowed = new boolean[cpuSetIdOfProcessor.length];
        for (int p = 0; p < cpuSetIdOfProcessor.length; p++) {
            allowed[p] = coreOfProcessor[p] >= 0 && contains(defaultCpuSetIds, cpuSetIdOfProcessor[p]);
        }
        return allowed;
    }

    @Override
    public int currentProcessor() {
        if (currentProcessorEx != null) {
            try {
                MemorySegment procNumber = scratch.get();
                currentProcessorEx.invokeExact(procNumber);
                int group = Short.toUnsignedInt(procNumber.get(ValueLayout.JAVA_SHORT, 0));
                int number = procNumber.get(ValueLayout.JAVA_BYTE, 2) & 0xFF;
                return group * GROUP_STRIDE + number;
            } catch (Throwable failed) {
                return -1;
            }
        }
        try {
            return (int) currentProcessor.invokeExact();
        } catch (Throwable failed) {
            return -1;
        }
    }

    @Override
    public int[] coreOfProcessor() {
        return coreOfProcessor.clone();
    }

    @Override
    public int[] efficiencyClassOfProcessor() {
        return efficiencyClassOfProcessor.clone();
    }

    private static MethodHandle downcall(Linker linker, SymbolLookup lib, String name, FunctionDescriptor desc) {
        return linker.downcallHandle(lib.find(name).orElseThrow(), desc);
    }

    private int[] readProcessDefaults() throws Throwable {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment required = arena.allocate(ValueLayout.JAVA_INT);
            int capacity = cpuSetIdOfProcessor.length;
            for (int attempt = 0; attempt < 3; attempt++) {
                MemorySegment buffer = arena.allocate(ValueLayout.JAVA_INT, capacity);
                required.set(ValueLayout.JAVA_INT, 0, 0);
                int ok = (int) getProcessDefaultCpuSets.invokeExact(process, buffer, capacity, required);
                int count = required.get(ValueLayout.JAVA_INT, 0);
                if (ok != 0 && count >= 0 && count <= capacity) {
                    int[] ids = new int[count];
                    for (int i = 0; i < count; i++) {
                        ids[i] = buffer.getAtIndex(ValueLayout.JAVA_INT, i);
                    }
                    return ids;
                }
                if (count <= capacity) {
                    break;
                }
                capacity = count;
            }
        }
        return null;
    }

    @Override
    public boolean restrictCurrentThread(int[] allowedProcessors) {
        try {
            if (allowedProcessors == null) {
                return (int) setSelectedCpuSets.invokeExact(thread, MemorySegment.NULL, 0) != 0;
            }
            if (allowedProcessors.length == 0) {
                return false;
            }
            MemorySegment selected = scratch.get();
            int count = 0;
            for (int processor : allowedProcessors) {
                if (processor < 0 || processor >= cpuSetIdOfProcessor.length || coreOfProcessor[processor] < 0) {
                    continue;
                }
                if (allowedByProcessDefault == null || allowedByProcessDefault[processor]) {
                    selected.setAtIndex(ValueLayout.JAVA_INT, count++, cpuSetIdOfProcessor[processor]);
                }
            }
            if (count == 0) {
                return false;
            }
            return (int) setSelectedCpuSets.invokeExact(thread, selected, count) != 0;
        } catch (Throwable failed) {
            return false;
        }
    }

    private static boolean contains(int[] ids, int id) {
        for (int candidate : ids) {
            if (candidate == id) {
                return true;
            }
        }
        return false;
    }
}
