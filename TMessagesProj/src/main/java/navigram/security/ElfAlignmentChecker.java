package navigram.security;

/**
 * Pure-Java ELF PT_LOAD alignment checker for Android 15/16 16 KB page-size readiness.
 * Non-blocking diagnostic utility.
 */
public final class ElfAlignmentChecker {

    public static final long PAGE_SIZE_16KB = 0x4000L;
    private static final long PT_LOAD = 1L;

    public static final class Report {
        public final boolean isElf;
        public final boolean is64Bit;
        public final long minLoadAlign;
        public final boolean aligned16Kb;
        public final int loadSegments;

        public Report(boolean isElf, boolean is64Bit, long minLoadAlign, boolean aligned16Kb, int loadSegments) {
            this.isElf = isElf;
            this.is64Bit = is64Bit;
            this.minLoadAlign = minLoadAlign;
            this.aligned16Kb = aligned16Kb;
            this.loadSegments = loadSegments;
        }
    }

    private ElfAlignmentChecker() {
    }

    public static Report inspect(byte[] elfBytes) {
        if (elfBytes == null || elfBytes.length < 64) {
            return new Report(false, false, 0L, false, 0);
        }
        if (elfBytes[0] != 0x7F || elfBytes[1] != 'E' || elfBytes[2] != 'L' || elfBytes[3] != 'F') {
            return new Report(false, false, 0L, false, 0);
        }
        boolean is64 = elfBytes[4] == 2;
        boolean isLe = elfBytes[5] == 1;
        long phoff = is64 ? readU64(elfBytes, 32, isLe) : readU32(elfBytes, 28, isLe);
        int phentsize = readU16(elfBytes, is64 ? 54 : 42, isLe);
        int phnum = readU16(elfBytes, is64 ? 56 : 44, isLe);
        if (phentsize <= 0 || phnum <= 0) {
            return new Report(true, is64, 0L, false, 0);
        }

        long minAlign = Long.MAX_VALUE;
        int loads = 0;
        for (int i = 0; i < phnum; i++) {
            long base = phoff + (long) i * phentsize;
            if (base < 0 || base + phentsize > elfBytes.length) {
                break;
            }
            long pType = readU32(elfBytes, (int) base, isLe);
            if (pType == PT_LOAD) {
                loads++;
                long pAlign = is64
                        ? readU64(elfBytes, (int) base + 48, isLe)
                        : readU32(elfBytes, (int) base + 28, isLe);
                if (pAlign < minAlign) {
                    minAlign = pAlign;
                }
            }
        }
        if (loads == 0) {
            return new Report(true, is64, 0L, false, 0);
        }
        return new Report(true, is64, minAlign, minAlign >= PAGE_SIZE_16KB, loads);
    }

    private static int readU16(byte[] b, int off, boolean le) {
        int b0 = b[off] & 0xFF;
        int b1 = b[off + 1] & 0xFF;
        return le ? (b0 | (b1 << 8)) : ((b0 << 8) | b1);
    }

    private static long readU32(byte[] b, int off, boolean le) {
        long b0 = b[off] & 0xFFL;
        long b1 = b[off + 1] & 0xFFL;
        long b2 = b[off + 2] & 0xFFL;
        long b3 = b[off + 3] & 0xFFL;
        return le
                ? (b0 | (b1 << 8) | (b2 << 16) | (b3 << 24))
                : ((b0 << 24) | (b1 << 16) | (b2 << 8) | b3);
    }

    private static long readU64(byte[] b, int off, boolean le) {
        long lo = le ? readU32(b, off, true) : readU32(b, off + 4, false);
        long hi = le ? readU32(b, off + 4, true) : readU32(b, off, false);
        return (hi << 32) | (lo & 0xFFFFFFFFL);
    }
}
