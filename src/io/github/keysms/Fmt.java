package io.github.keysms;

import java.util.Calendar;

/** Даты по-русски. */
final class Fmt {
    private static final Calendar A = Calendar.getInstance(), B = Calendar.getInstance();
    static final String[] MONTHS = {"янв", "фев", "мар", "апр", "мая", "июн", "июл", "авг", "сен", "окт", "ноя", "дек"};

    private Fmt() {}

    // A и B общие, а списки читаются в рабочем потоке — поэтому synchronized.
    static synchronized boolean sameDay(long a, long b) {
        A.setTimeInMillis(a);
        B.setTimeInMillis(b);
        return A.get(Calendar.YEAR) == B.get(Calendar.YEAR) && A.get(Calendar.DAY_OF_YEAR) == B.get(Calendar.DAY_OF_YEAR);
    }

    static String two(int v) {
        return v < 10 ? "0" + v : String.valueOf(v);
    }

    static synchronized String hm(long t) {
        A.setTimeInMillis(t);
        return A.get(Calendar.HOUR_OF_DAY) + ":" + two(A.get(Calendar.MINUTE));
    }

    /** Коротко для списка: «14:05», «Вчера», «3 дек», «03.12.25». */
    static synchronized String when(long t) {
        long now = System.currentTimeMillis();
        if (sameDay(t, now)) return hm(t);
        if (sameDay(t, now - 86_400_000L)) return "Вчера";
        A.setTimeInMillis(t);
        B.setTimeInMillis(now);
        if (A.get(Calendar.YEAR) == B.get(Calendar.YEAR)) return A.get(Calendar.DAY_OF_MONTH) + " " + MONTHS[A.get(Calendar.MONTH)];
        return two(A.get(Calendar.DAY_OF_MONTH)) + "." + two(A.get(Calendar.MONTH) + 1) + "." + two(A.get(Calendar.YEAR) % 100);
    }

    /** Разделитель дней в беседе: «Сегодня», «Вчера», «3 дек», «3 дек 2024». */
    static synchronized String day(long t) {
        long now = System.currentTimeMillis();
        if (sameDay(t, now)) return "Сегодня";
        if (sameDay(t, now - 86_400_000L)) return "Вчера";
        A.setTimeInMillis(t);
        B.setTimeInMillis(now);
        return A.get(Calendar.DAY_OF_MONTH) + " " + MONTHS[A.get(Calendar.MONTH)]
                + (A.get(Calendar.YEAR) != B.get(Calendar.YEAR) ? " " + A.get(Calendar.YEAR) : "");
    }

    /** Полностью: «Сегодня, 14:05», «3 дек, 9:30». */
    static String full(long t) {
        return day(t) + ", " + hm(t);
    }
}
