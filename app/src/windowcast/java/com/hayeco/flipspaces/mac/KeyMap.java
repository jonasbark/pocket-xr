package com.hayeco.flipspaces.mac;

import android.view.KeyEvent;

/** Android key codes -> macOS virtual key codes (ANSI layout). */
public final class KeyMap {
    static final int CMD = 1, SHIFT = 2, OPT = 4, CTRL = 8;

    private KeyMap() { }

    /** Non-printing keys. -1 if not special. */
    static int special(int kc) {
        switch (kc) {
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER: return 36;
            case KeyEvent.KEYCODE_DEL: return 51;
            case KeyEvent.KEYCODE_FORWARD_DEL: return 117;
            case KeyEvent.KEYCODE_TAB: return 48;
            case KeyEvent.KEYCODE_ESCAPE: return 53;
            case KeyEvent.KEYCODE_DPAD_LEFT: return 123;
            case KeyEvent.KEYCODE_DPAD_RIGHT: return 124;
            case KeyEvent.KEYCODE_DPAD_DOWN: return 125;
            case KeyEvent.KEYCODE_DPAD_UP: return 126;
            case KeyEvent.KEYCODE_MOVE_HOME: return 115;
            case KeyEvent.KEYCODE_MOVE_END: return 119;
            case KeyEvent.KEYCODE_PAGE_UP: return 116;
            case KeyEvent.KEYCODE_PAGE_DOWN: return 121;
            case KeyEvent.KEYCODE_F1: return 122;
            case KeyEvent.KEYCODE_F2: return 120;
            case KeyEvent.KEYCODE_F3: return 99;
            case KeyEvent.KEYCODE_F4: return 118;
            case KeyEvent.KEYCODE_F5: return 96;
            case KeyEvent.KEYCODE_F6: return 97;
            case KeyEvent.KEYCODE_F7: return 98;
            case KeyEvent.KEYCODE_F8: return 100;
            case KeyEvent.KEYCODE_F9: return 101;
            case KeyEvent.KEYCODE_F10: return 109;
            case KeyEvent.KEYCODE_F11: return 103;
            case KeyEvent.KEYCODE_F12: return 111;
            default: return -1;
        }
    }

    private static final int[] LETTERS = {
            // A  B   C  D  E   F  G  H  I   J   K   L   M   N   O   P   Q   R   S  T   U   V  W   X  Y   Z
            0, 11, 8, 2, 14, 3, 5, 4, 34, 38, 40, 37, 46, 45, 31, 35, 12, 15, 1, 17, 32, 9, 13, 7, 16, 6
    };
    private static final int[] DIGITS = {29, 18, 19, 20, 21, 23, 22, 26, 28, 25}; // 0..9

    /** Any key, for shortcuts (cmd+c etc). -1 if unknown. */
    static int any(int kc) {
        int s = special(kc);
        if (s >= 0) return s;
        if (kc >= KeyEvent.KEYCODE_A && kc <= KeyEvent.KEYCODE_Z) return LETTERS[kc - KeyEvent.KEYCODE_A];
        if (kc >= KeyEvent.KEYCODE_0 && kc <= KeyEvent.KEYCODE_9) return DIGITS[kc - KeyEvent.KEYCODE_0];
        switch (kc) {
            case KeyEvent.KEYCODE_SPACE: return 49;
            case KeyEvent.KEYCODE_MINUS: return 27;
            case KeyEvent.KEYCODE_EQUALS: return 24;
            case KeyEvent.KEYCODE_LEFT_BRACKET: return 33;
            case KeyEvent.KEYCODE_RIGHT_BRACKET: return 30;
            case KeyEvent.KEYCODE_BACKSLASH: return 42;
            case KeyEvent.KEYCODE_SEMICOLON: return 41;
            case KeyEvent.KEYCODE_APOSTROPHE: return 39;
            case KeyEvent.KEYCODE_COMMA: return 43;
            case KeyEvent.KEYCODE_PERIOD: return 47;
            case KeyEvent.KEYCODE_SLASH: return 44;
            case KeyEvent.KEYCODE_GRAVE: return 50;
            default: return -1;
        }
    }

    /** Meta and Ctrl both map to Cmd so PC-style shortcuts work; Alt = Option. */
    static int modifiers(KeyEvent e) {
        return modifiers(e.getMetaState());
    }

    /** The same from a meta state (a mouse click's: ⌘-click, ⇧-click). */
    static int modifiers(int meta) {
        int m = 0;
        if ((meta & (KeyEvent.META_META_ON | KeyEvent.META_CTRL_ON)) != 0) m |= CMD;
        if ((meta & KeyEvent.META_SHIFT_ON) != 0) m |= SHIFT;
        if ((meta & KeyEvent.META_ALT_ON) != 0) m |= OPT;
        return m;
    }
}
