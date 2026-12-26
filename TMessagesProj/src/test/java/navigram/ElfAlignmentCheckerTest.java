package navigram;

import org.junit.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import navigram.security.ElfAlignmentChecker;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ElfAlignmentCheckerTest {

    private static byte[] buildMinimalElf64(long ptLoadAlign) {
        byte[] buf = new byte[128];
        ByteBuffer bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);
        buf[0] = 0x7F;
        buf[1] = 'E';
        buf[2] = 'L';
        buf[3] = 'F';
        buf[4] = 2; // ELF64
        buf[5] = 1; // Little-endian
        bb.putLong(32, 64L);  // e_phoff
        bb.putShort(54, (short) 56); // e_phentsize
        bb.putShort(56, (short) 1);  // e_phnum
        bb.putInt(64, 1); // p_type = PT_LOAD
        bb.putLong(64 + 48, ptLoadAlign); // p_align
        return buf;
    }

    @Test
    public void distinguishes16KbPassFrom4KbWarn() {
        ElfAlignmentChecker.Report ok = ElfAlignmentChecker.inspect(buildMinimalElf64(0x4000L));
        assertTrue(ok.isElf);
        assertTrue(ok.is64Bit);
        assertTrue(ok.aligned16Kb);
        assertEquals(0x4000L, ok.minLoadAlign);

        ElfAlignmentChecker.Report warn = ElfAlignmentChecker.inspect(buildMinimalElf64(0x1000L));
        assertTrue(warn.isElf);
        assertFalse(warn.aligned16Kb);
        assertEquals(0x1000L, warn.minLoadAlign);
    }
}
