package nyx;

/**
 * Turns the noise-cancelling state the headphones last reported into the "NC at full" command.
 *
 * Payload: [command, layout, valueChange, on/off, layout-specific bytes...]. The layouts are the
 * NcAsmInquiredType values in Sound Connect 13.4.0, whose checks fix each one's length.
 */
public final class NcPayload {
    public static final byte GET = 0x66, RET = 0x67, SET = 0x68, NOTIFY = 0x69;

    private static final byte ON = 1, DUAL = 2;

    private NcPayload() {}

    /** Expected length for a layout that has noise cancelling, or -1. */
    private static int length(int layout) {
        switch (layout) {
            case 1: return 5;
            case 17: case 18: case 19: case 20: case 23: case 24: return 7;
            case 21: case 22: return 8;
            case 25: return 9;
            default: return -1; // ambient-only, button and test-mode messages
        }
    }

    public static boolean isNcState(byte[] p) {
        return p != null && p.length > 4 && p.length == length(p[1]);
    }

    /** The command for full noise cancelling, keeping the settings that do not affect it. */
    public static byte[] max(byte[] state) {
        byte[] p = state.clone();
        p[0] = SET;
        p[2] = 1; // a finished change, not a slider being dragged
        p[3] = ON;
        switch (p[1]) {
            case 1: p[4] = ON; break;
            case 17: case 19: p[4] = ON; p[6] = 0; break;   // NC on, ambient off / level 0
            case 18: case 20: p[4] = DUAL; p[6] = 0; break;
            case 21: case 22: p[4] = 0; p[5] = DUAL; break; // mode 0 is NC, 1 is ambient
            default: p[4] = 0; break;                       // 23-25: always dual, only a mode
        }
        return p;
    }

    public static boolean isMax(byte[] state) {
        byte[] want = max(state);
        for (int i = 3; i < want.length; i++) if (want[i] != state[i]) return false;
        return true;
    }
}
