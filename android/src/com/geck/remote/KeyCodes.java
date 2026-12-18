package com.geck.remote;

/** Key code table - MUST match pc/src/core/keys.c (ids order). */
public final class KeyCodes {
    private KeyCodes() {}

    /** Stable ids (ASCII). Index = wire keycode. */
    public static final String[] IDS = {
        "NONE", "W", "A", "S", "D",
        "UP", "DOWN", "LEFT", "RIGHT",
        "Z", "X", "C", "SPACE",
        "1", "2", "3", "4", "5",
        "Q", "E", "TAB", "ENTER", "ESC", "P", "DELETE", "F",
        "SHIFT", "CTRL", "ALT",
        "R", "T", "G", "V", "B", "H", "J", "K", "L", "M", "N", "U", "I", "O",
        "6", "7", "8", "9", "0",
        "F1", "F2", "F3", "F4", "F5", "F6", "F7", "F8", "F9", "F10", "F11", "F12",
        "INSERT", "HOME", "END", "PGUP", "PGDN",
        "BACKSPACE", "BACKSLASH", "MINUS", "EQUAL", "COMMA", "PERIOD", "SLASH",
        "SEMICOLON", "APOSTROPHE", "GRAVE", "LBRACKET", "RBRACKET", "CAPSLOCK", "NUMLOCK"
    };

    /** Human labels for the remap UI (same order as IDS). */
    public static final String[] LABELS_RU = {
        "—", "W", "A", "S", "D",
        "Стрелка вверх", "Стрелка вниз", "Стрелка влево", "Стрелка вправо",
        "Z", "X", "C", "Пробел",
        "1", "2", "3", "4", "5",
        "Q", "E", "Tab", "Enter", "Esc", "P", "Delete", "F",
        "Shift", "Ctrl", "Alt",
        "R", "T", "G", "V", "B", "H", "J", "K", "L", "M", "N", "U", "I", "O",
        "6", "7", "8", "9", "0",
        "F1", "F2", "F3", "F4", "F5", "F6", "F7", "F8", "F9", "F10", "F11", "F12",
        "Insert", "Home", "End", "PageUp", "PageDown",
        "Backspace", "\\", "-", "=", ",", ".", "/",
        ";", "'", "`", "[", "]", "CapsLock", "NumLock"
    };

    /* Action ids (must match geck_action enum). */
    public static final int ACT_FORWARD = 0;
    public static final int ACT_BACK = 1;
    public static final int ACT_LEFT = 2;
    public static final int ACT_RIGHT = 3;
    public static final int ACT_TURRET_LEFT = 4;
    public static final int ACT_TURRET_RIGHT = 5;
    public static final int ACT_TURRET_CENTER = 6;
    public static final int ACT_FIRE = 7;
    public static final int ACT_SUPPLY1 = 8;
    public static final int ACT_SUPPLY2 = 9;
    public static final int ACT_SUPPLY3 = 10;
    public static final int ACT_SUPPLY4 = 11;
    public static final int ACT_SUPPLY5 = 12;
    public static final int ACT_CAM_UP = 13;
    public static final int ACT_CAM_DOWN = 14;
    public static final int ACT_STATS = 15;
    public static final int ACT_PAUSE = 16;
    public static final int ACT_SELF_DESTRUCT = 17;
    public static final int ACT_CHAT = 18;
    public static final int ACT_DROP_FLAG = 19;
    public static final int ACT_ESCAPE = 20;
    public static final int ACT_ENTER = 21;
    public static final int ACTION_COUNT = 22;

    public static final String[] ACTION_NAMES_RU = {
        "Движение вперёд", "Движение назад", "Поворот корпуса влево", "Поворот корпуса вправо",
        "Башня влево", "Башня вправо", "Центрировать башню", "Выстрел",
        "Припас 1 (аптечка)", "Припас 2 (двойная защита)", "Припас 3 (двойной урон)",
        "Припас 4 (нитро)", "Припас 5 (мина)",
        "Камера вверх", "Камера вниз", "Статистика (Tab)", "Пауза (P)",
        "Самоуничтожение (Delete)", "Чат (Enter)", "Сбросить флаг (F)",
        "Выход (Esc)", "Подтвердить (Enter)"
    };

    private static int idx(String id) {
        for (int i = 0; i < IDS.length; i++) if (IDS[i].equals(id)) return i;
        return 0;
    }

    public static int[] defaultMap() {
        int[] m = new int[ACTION_COUNT];
        m[ACT_FORWARD] = idx("W");
        m[ACT_BACK] = idx("S");
        m[ACT_LEFT] = idx("A");
        m[ACT_RIGHT] = idx("D");
        m[ACT_TURRET_LEFT] = idx("Z");
        m[ACT_TURRET_RIGHT] = idx("X");
        m[ACT_TURRET_CENTER] = idx("C");
        m[ACT_FIRE] = idx("SPACE");
        m[ACT_SUPPLY1] = idx("1");
        m[ACT_SUPPLY2] = idx("2");
        m[ACT_SUPPLY3] = idx("3");
        m[ACT_SUPPLY4] = idx("4");
        m[ACT_SUPPLY5] = idx("5");
        m[ACT_CAM_UP] = idx("Q");
        m[ACT_CAM_DOWN] = idx("E");
        m[ACT_STATS] = idx("TAB");
        m[ACT_PAUSE] = idx("P");
        m[ACT_SELF_DESTRUCT] = idx("DELETE");
        m[ACT_CHAT] = idx("ENTER");
        m[ACT_DROP_FLAG] = idx("F");
        m[ACT_ESCAPE] = idx("ESC");
        m[ACT_ENTER] = idx("ENTER");
        return m;
    }

    public static int[] arrowMap() {
        int[] m = defaultMap();
        m[ACT_FORWARD] = idx("UP");
        m[ACT_BACK] = idx("DOWN");
        m[ACT_LEFT] = idx("LEFT");
        m[ACT_RIGHT] = idx("RIGHT");
        return m;
    }

    public static String labelOf(int keycode) {
        if (keycode < 0 || keycode >= LABELS_RU.length) return "?";
        return LABELS_RU[keycode];
    }
}
