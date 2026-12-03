package io.github.keysms;

/**
 * Поиск по кнопкам: имя кодируется цифрами T9 (русские и латинские буквы), запрос — цифры.
 * Совпадение: запрос с начала любого слова (может продолжаться в следующие слова: «ивапе» → «Иван Петров»),
 * инициалы («ИП») или подстрока номера.
 */
final class T9 {
    static final String[] KEYS = {" ", ".,!?", "абвгabc", "дежзёdef", "ийклghi", "мнопjkl", "рстуmno",
            "фхцчpqrs", "шщъыtuv", "ьэюяwxyz"};
    private static final char[] MAP = new char[0x500];

    static {
        for (int d = 2; d <= 9; d++) {
            for (char ch : KEYS[d].toCharArray()) MAP[ch] = (char) ('0' + d);
        }
        for (char ch = '0'; ch <= '9'; ch++) MAP[ch] = ch;
    }

    private T9() {}

    static char digit(char ch) {
        ch = Character.toLowerCase(ch);
        return ch < MAP.length ? MAP[ch] : 0;
    }

    /** Ключ имени: цифры без пробелов + отметки начала слов (через '|') + инициалы. */
    static String key(String name) {
        if (name == null) return "";
        StringBuilder digits = new StringBuilder(name.length()), starts = new StringBuilder(), init = new StringBuilder();
        boolean word = false;
        for (int i = 0; i < name.length(); i++) {
            char dg = digit(name.charAt(i));
            if (dg == 0) { word = false; continue; }
            if (!word) {
                starts.append((char) ('A' + Math.min(digits.length(), 57)));
                init.append(dg);
                word = true;
            }
            digits.append(dg);
        }
        return digits + "|" + starts + "|" + init;
    }

    /** 0 — нет, 3 — с начала имени, 2 — с начала слова/инициалы, 1 — в номере. */
    static int match(String key, String numberDigits, String q) {
        if (q.isEmpty()) return 3;
        int a = key.indexOf('|'), b = key.indexOf('|', a + 1);
        String digits = key.substring(0, a), init = key.substring(b + 1);
        if (digits.startsWith(q)) return 3;
        for (int i = a + 1; i < b; i++) {
            int pos = key.charAt(i) - 'A';
            if (digits.startsWith(q, pos)) return 2;
        }
        if (q.length() >= 2 && init.startsWith(q)) return 2;
        if (numberDigits != null && q.length() >= 2 && numberDigits.contains(q)) return 1;
        return 0;
    }

    /** Только цифры (и +) номера. */
    static String digitsOf(String number) {
        if (number == null) return "";
        StringBuilder sb = new StringBuilder(number.length());
        for (int i = 0; i < number.length(); i++) {
            char ch = number.charAt(i);
            if (ch >= '0' && ch <= '9') sb.append(ch);
        }
        return sb.toString();
    }

    /** Буквы клавиши для подсказки в строке поиска: 2 → «абвг». */
    static String letters(char d) {
        int k = d - '0';
        if (k < 2 || k > 9) return String.valueOf(d);
        String s = KEYS[k];
        int lat = 0;
        while (lat < s.length() && s.charAt(lat) >= 0x400) lat++;
        return s.substring(0, lat);
    }
}
